package com.fintech.transaction;

import com.fintech.common.gcp.FirestoreStore;
import com.fintech.common.gcp.PubSubUtil;
import com.fintech.common.http.BaseHTTPServer;
import com.fintech.common.http.MetricsHandler;
import com.fintech.common.model.TxEvent;
import com.fintech.common.model.TxResult;
import com.fintech.common.util.Env;
import com.fintech.common.util.JsonUtil;
import com.fintech.common.util.MoneyUtil;
import com.google.api.core.ApiFuture;
import com.google.cloud.firestore.*;
import com.google.cloud.pubsub.v1.*;
import com.google.protobuf.ByteString;
import com.google.pubsub.v1.*;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * TransactionService
 * - consumes Pub/Sub events (tx-events) from subscription
 * - applies transfer atomically in Firestore transaction
 * - publishes confirmation event
 *
 * Also exposes:
 *  - GET /status
 *  - GET /internal/metrics
 *
 * Env:
 *  - PORT=8083
 *  - TX_EVENTS_SUB=tx-events-sub
 *  - TX_CONFIRMED_TOPIC=tx-confirmed
 */
public class TransactionServiceMain extends BaseHTTPServer {
    private static final String SERVICE_NAME = "TransactionService";
    private final MetricsHandler metrics = new MetricsHandler();

    private final Firestore db = FirestoreStore.db();
    private final String subId = Env.get("TX_EVENTS_SUB", "tx-events-sub");
    private final Publisher confirmedPublisher;

    public static void main(String[] args) throws Exception {
        int port = Env.getInt("PORT", 8083);
        TransactionServiceMain svc = new TransactionServiceMain(port);
        svc.start(); // http
        svc.startSubscriber(); // pubsub
    }

    public TransactionServiceMain(int port) throws Exception {
        super(port);
        this.confirmedPublisher = PubSubUtil.newPublisher(Env.get("TX_CONFIRMED_TOPIC", "tx-confirmed"));
    }

    @Override
    protected void configureContexts() {
        server.createContext("/status", ex -> handleStatus(ex, SERVICE_NAME));
        server.createContext("/internal/metrics", ex -> metrics.handle(this, ex, SERVICE_NAME));
    }

    private void startSubscriber() throws Exception {
        String projectId = com.google.cloud.ServiceOptions.getDefaultProjectId();
        if (projectId == null || projectId.isBlank()) throw new IllegalStateException("No projectId (set GOOGLE_CLOUD_PROJECT)");

        ProjectSubscriptionName subName = ProjectSubscriptionName.of(projectId, subId);

        MessageReceiver receiver = (PubsubMessage msg, AckReplyConsumer consumer) -> {
            try {
                String json = msg.getData().toStringUtf8();
                TxEvent ev = JsonUtil.fromJson(json, TxEvent.class);
                if (ev == null || ev.txId == null || ev.txId.isBlank()) {
                    consumer.ack();
                    return;
                }
                TxResult r = processTransfer(ev);

                // Publish result (best effort; if publish fails, nack to retry)
                String out = JsonUtil.toJson(r);
                ApiFuture<String> fut = PubSubUtil.publishJson(confirmedPublisher, out, Map.of(
                        "txId", r.txId,
                        "status", r.status
                ));
                fut.get(10, TimeUnit.SECONDS);

                consumer.ack();
            } catch (IllegalArgumentException bad) {
                consumer.ack(); // invalid payload, don't retry forever
            } catch (Exception e) {
                consumer.nack(); // retry
            }
        };

        Subscriber subscriber = Subscriber.newBuilder(subName, receiver).build();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { subscriber.stopAsync().awaitTerminated(); } catch (Exception ignored) {}
            try { confirmedPublisher.shutdown(); confirmedPublisher.awaitTermination(5, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }));

        subscriber.startAsync().awaitRunning();
        log.info("Subscriber running on {}", subName.toString());
    }

    private TxResult processTransfer(TxEvent ev) throws Exception {
        long now = Instant.now().toEpochMilli();
        TxResult out = new TxResult();
        out.txId = ev.txId;
        out.fromCurp = ev.fromCurp;
        out.toCurp = ev.toCurp;
        out.amountCents = ev.amountCents;
        out.processedAtEpochMs = now;

        db.runTransaction(tr -> {
            DocumentReference txRef = db.collection("transactions").document(ev.txId);
            DocumentSnapshot txSnap = tr.get(txRef).get();
            if (!txSnap.exists()) {
                // Create missing tx doc to keep consistency
                tr.set(txRef, Map.of(
                        "txId", ev.txId,
                        "type", "TRANSFER",
                        "fromCurp", ev.fromCurp,
                        "toCurp", ev.toCurp,
                        "amountCents", ev.amountCents,
                        "status", "PENDING",
                        "createdAtEpochMs", ev.createdAtEpochMs,
                        "processedAtEpochMs", 0L,
                        "reason", "",
                        "participants", java.util.List.of(ev.fromCurp, ev.toCurp)
                ));
            } else {
                String status = String.valueOf(txSnap.getString("status"));
                if (!"PENDING".equalsIgnoreCase(status)) {
                    out.status = status.toUpperCase();
                    out.reason = String.valueOf(txSnap.getString("reason"));
                    out.processedAtEpochMs = txSnap.getLong("processedAtEpochMs") == null ? now : txSnap.getLong("processedAtEpochMs");
                    return null; // idempotent
                }
            }

            if (ev.amountCents <= 0) {
                out.status = "REJECTED";
                out.reason = "INVALID_AMOUNT";
                tr.update(txRef, Map.of("status", out.status, "reason", out.reason, "processedAtEpochMs", now));
                return null;
            }

            DocumentReference fromRef = db.collection("accounts").document(ev.fromCurp);
            DocumentReference toRef = db.collection("accounts").document(ev.toCurp);

            DocumentSnapshot fromSnap = tr.get(fromRef).get();
            DocumentSnapshot toSnap = tr.get(toRef).get();

            long fromBal = fromSnap.exists() && fromSnap.getLong("balanceCents") != null ? fromSnap.getLong("balanceCents") : 0L;
            long toBal = toSnap.exists() && toSnap.getLong("balanceCents") != null ? toSnap.getLong("balanceCents") : 0L;

            if (fromBal < ev.amountCents) {
                out.status = "REJECTED";
                out.reason = "INSUFFICIENT_FUNDS";
                tr.update(txRef, Map.of("status", out.status, "reason", out.reason, "processedAtEpochMs", now));
                return null;
            }

            long newFrom = fromBal - ev.amountCents;
            long newTo = safeAdd(toBal, ev.amountCents);

            tr.set(fromRef, Map.of("curp", ev.fromCurp, "balanceCents", newFrom, "updatedAtEpochMs", now), SetOptions.merge());
            tr.set(toRef, Map.of("curp", ev.toCurp, "balanceCents", newTo, "updatedAtEpochMs", now), SetOptions.merge());

            out.status = "CONFIRMED";
            out.reason = "";
            tr.update(txRef, Map.of("status", out.status, "reason", out.reason, "processedAtEpochMs", now));
            return null;
        }).get();

        if (out.status == null || out.status.isBlank()) {
            out.status = "CONFIRMED";
            out.reason = "";
        }
        return out;
    }

    private static long safeAdd(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) throw new IllegalArgumentException("Overflow");
        return r;
    }
}
