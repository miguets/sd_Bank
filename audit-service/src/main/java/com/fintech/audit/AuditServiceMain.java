package com.fintech.audit;

import com.fintech.common.gcp.FirestoreStore;
import com.fintech.common.gcp.GcsLogWriter;
import com.fintech.common.http.BaseHTTPServer;
import com.fintech.common.http.MetricsHandler;
import com.fintech.common.util.Env;
import com.fintech.common.util.JsonUtil;
import com.google.cloud.ServiceOptions;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.pubsub.v1.AckReplyConsumer;
import com.google.cloud.pubsub.v1.MessageReceiver;
import com.google.cloud.pubsub.v1.Subscriber;
import com.google.pubsub.v1.PubsubMessage;
import com.google.pubsub.v1.ProjectSubscriptionName;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * AuditService
 * - listens tx-events + tx-confirmed and stores logs (GCS and/or Firestore)
 *
 * Env:
 *  - PORT=8084
 *  - AUDIT_SUB_EVENTS=tx-events-audit-sub
 *  - AUDIT_SUB_CONFIRMED=tx-confirmed-audit-sub
 *  - GCS_LOG_BUCKET=<bucket> (optional but recommended)
 */
public class AuditServiceMain extends BaseHTTPServer {
    private static final String SERVICE_NAME = "AuditService";
    private final MetricsHandler metrics = new MetricsHandler();

    private final Firestore db = FirestoreStore.db();
    private final GcsLogWriter gcs = new GcsLogWriter();

    private final String subEvents = Env.get("AUDIT_SUB_EVENTS", "tx-events-audit-sub");
    private final String subConfirmed = Env.get("AUDIT_SUB_CONFIRMED", "tx-confirmed-audit-sub");

    public static void main(String[] args) throws Exception {
        int port = Env.getInt("PORT", 8084);
        AuditServiceMain svc = new AuditServiceMain(port);
        svc.start();
        svc.startSubscribers();
    }

    public AuditServiceMain(int port) {
        super(port);
    }

    @Override
    protected void configureContexts() {
        server.createContext("/status", ex -> handleStatus(ex, SERVICE_NAME));
        server.createContext("/internal/metrics", ex -> metrics.handle(this, ex, SERVICE_NAME));
    }

    private void startSubscribers() throws Exception {
        String projectId = ServiceOptions.getDefaultProjectId();
        if (projectId == null || projectId.isBlank()) throw new IllegalStateException("No projectId (set GOOGLE_CLOUD_PROJECT)");

        Subscriber s1 = Subscriber.newBuilder(ProjectSubscriptionName.of(projectId, subEvents), receiver("tx-events")).build();
        Subscriber s2 = Subscriber.newBuilder(ProjectSubscriptionName.of(projectId, subConfirmed), receiver("tx-confirmed")).build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { s1.stopAsync().awaitTerminated(); } catch (Exception ignored) {}
            try { s2.stopAsync().awaitTerminated(); } catch (Exception ignored) {}
        }));

        s1.startAsync().awaitRunning();
        s2.startAsync().awaitRunning();
        log.info("Audit subscribers running: {}, {}", subEvents, subConfirmed);
    }

    private MessageReceiver receiver(String category) {
        return (PubsubMessage msg, AckReplyConsumer consumer) -> {
            try {
                String json = msg.getData().toStringUtf8();
                Object obj;
                try {
                    obj = JsonUtil.fromJson(json, Map.class);
                } catch (Exception e) {
                    obj = Map.of("raw", json);
                }

                long now = Instant.now().toEpochMilli();
                String id = category + "-" + now + "-" + UUID.randomUUID().toString().replace("-", "");

                // Firestore audit
                db.collection("audit_logs").document(id).set(Map.of(
                        "id", id,
                        "category", category,
                        "tsEpochMs", now,
                        "data", obj
                )).get();

                // GCS immutable log
                gcs.write(category, Map.of(
                        "id", id,
                        "category", category,
                        "tsEpochMs", now,
                        "messageId", msg.getMessageId(),
                        "attributes", msg.getAttributesMap(),
                        "data", obj
                ));

                consumer.ack();
            } catch (Exception e) {
                consumer.nack();
            }
        };
    }
}
