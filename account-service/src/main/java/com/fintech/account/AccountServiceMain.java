package com.fintech.account;

import com.fintech.common.gcp.FirestoreStore;
import com.fintech.common.gcp.PubSubUtil;
import com.fintech.common.http.AuthContext;
import com.fintech.common.http.BaseHTTPServer;
import com.fintech.common.http.MetricsHandler;
import com.fintech.common.model.TxEvent;
import com.fintech.common.util.Env;
import com.fintech.common.util.HttpExchangeUtil;
import com.fintech.common.util.JsonUtil;
import com.fintech.common.util.MoneyUtil;
import com.google.cloud.firestore.*;
import com.google.cloud.pubsub.v1.Publisher;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * AccountService
 * - balance/deposit/withdraw/transfer
 * - admin endpoints (requires ADMIN)
 *
 * Env:
 *  - PORT=8082
 *  - TX_EVENTS_TOPIC=tx-events
 *  - MONITOR_KEY or SECRET_MONITOR_KEY
 */
public class AccountServiceMain extends BaseHTTPServer {
    private static final String SERVICE_NAME = "AccountService";
    private final MetricsHandler metrics = new MetricsHandler();
    private final Firestore db = FirestoreStore.db();
    private final Publisher txPublisher;

    public static void main(String[] args) throws Exception {
        int port = Env.getInt("PORT", 8082);
        new AccountServiceMain(port).start();
    }

    public AccountServiceMain(int port) throws Exception {
        super(port);
        this.txPublisher = PubSubUtil.newPublisher(Env.get("TX_EVENTS_TOPIC", "tx-events"));
    }

    @Override
    protected void configureContexts() {
        server.createContext("/status", ex -> handleStatus(ex, SERVICE_NAME));
        server.createContext("/internal/metrics", ex -> metrics.handle(this, ex, SERVICE_NAME));

        // user
        server.createContext("/account/balance", ex -> withErrorHandling(ex, this::handleBalance));
        server.createContext("/account/deposit", ex -> withErrorHandling(ex, this::handleDeposit));
        server.createContext("/account/withdraw", ex -> withErrorHandling(ex, this::handleWithdraw));
        server.createContext("/account/transfer", ex -> withErrorHandling(ex, this::handleTransfer));
        server.createContext("/account/transactions", ex -> withErrorHandling(ex, this::handleUserTransactions));

        // admin
        server.createContext("/admin/total", ex -> withErrorHandling(ex, this::handleAdminTotal));
        server.createContext("/admin/users", ex -> withErrorHandling(ex, this::handleAdminUsers));
        server.createContext("/admin/user/transactions", ex -> withErrorHandling(ex, this::handleAdminUserTransactions));
        server.createContext("/admin/metrics/tx", ex -> withErrorHandling(ex, this::handleAdminMetrics));
    }

    private void handleBalance(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "GET");
        AuthContext ctx = requireAuth(ex);

        DocumentSnapshot snap = db.collection("accounts").document(ctx.curp).get().get();
        if (!snap.exists()) throw new IllegalArgumentException("Cuenta no existe");
        long cents = snap.getLong("balanceCents") == null ? 0L : snap.getLong("balanceCents");

        HttpExchangeUtil.sendJson(ex, 200, Map.of(
                "curp", ctx.curp,
                "balanceCents", cents,
                "balanceMx", MoneyUtil.centsToMx(cents)
        ));
    }

    private void handleDeposit(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "POST");
        AuthContext ctx = requireAuth(ex);

        String body = HttpExchangeUtil.readBodyUtf8(ex, 32_000);
        @SuppressWarnings("unchecked")
        Map<String,Object> req = JsonUtil.fromJson(body, Map.class);

        long amountCents = MoneyUtil.mxToCents(req.get("amount"));
        if (amountCents <= 0) throw new IllegalArgumentException("amount inválido");

        String txId = "D-" + UUID.randomUUID().toString().replace("-", "");

        long now = Instant.now().toEpochMilli();

        db.runTransaction(tr -> {
            DocumentReference acctRef = db.collection("accounts").document(ctx.curp);
            DocumentSnapshot snap = tr.get(acctRef).get();
            long bal = snap.exists() && snap.getLong("balanceCents") != null ? snap.getLong("balanceCents") : 0L;

            long newBal = safeAdd(bal, amountCents);
            tr.set(acctRef, Map.of(
                    "curp", ctx.curp,
                    "balanceCents", newBal,
                    "updatedAtEpochMs", now
            ), SetOptions.merge());

            Map<String,Object> tx = txDoc(txId, "DEPOSIT", ctx.curp, ctx.curp, amountCents, "CONFIRMED", now, now, "");
            tr.set(db.collection("transactions").document(txId), tx);
            return null;
        }).get();

        HttpExchangeUtil.sendJson(ex, 200, Map.of("ok", true, "txId", txId));
    }

    private void handleWithdraw(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "POST");
        AuthContext ctx = requireAuth(ex);

        String body = HttpExchangeUtil.readBodyUtf8(ex, 32_000);
        @SuppressWarnings("unchecked")
        Map<String,Object> req = JsonUtil.fromJson(body, Map.class);

        long amountCents = MoneyUtil.mxToCents(req.get("amount"));
        if (amountCents <= 0) throw new IllegalArgumentException("amount inválido");

        String txId = "W-" + UUID.randomUUID().toString().replace("-", "");
        long now = Instant.now().toEpochMilli();

        db.runTransaction(tr -> {
            DocumentReference acctRef = db.collection("accounts").document(ctx.curp);
            DocumentSnapshot snap = tr.get(acctRef).get();
            long bal = snap.exists() && snap.getLong("balanceCents") != null ? snap.getLong("balanceCents") : 0L;

            if (bal < amountCents) throw new IllegalArgumentException("Fondos insuficientes");

            long newBal = bal - amountCents;
            tr.set(acctRef, Map.of(
                    "curp", ctx.curp,
                    "balanceCents", newBal,
                    "updatedAtEpochMs", now
            ), SetOptions.merge());

            Map<String,Object> tx = txDoc(txId, "WITHDRAW", ctx.curp, ctx.curp, amountCents, "CONFIRMED", now, now, "");
            tr.set(db.collection("transactions").document(txId), tx);
            return null;
        }).get();

        HttpExchangeUtil.sendJson(ex, 200, Map.of("ok", true, "txId", txId));
    }

    private void handleTransfer(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "POST");
        AuthContext ctx = requireAuth(ex);

        String body = HttpExchangeUtil.readBodyUtf8(ex, 32_000);
        @SuppressWarnings("unchecked")
        Map<String,Object> req = JsonUtil.fromJson(body, Map.class);

        String toCurp = String.valueOf(req.getOrDefault("toCurp","")).trim().toUpperCase();
        if (toCurp.isBlank() || toCurp.length() != 18) throw new IllegalArgumentException("toCurp inválido");
        if (toCurp.equals(ctx.curp)) throw new IllegalArgumentException("No puedes transferir a ti mismo");

        long amountCents = MoneyUtil.mxToCents(req.get("amount"));
        String txId = "T-" + UUID.randomUUID().toString().replace("-", "");
        long now = Instant.now().toEpochMilli();

        // Create tx doc PENDING (balances updated by TransactionService)
        Map<String,Object> tx = txDoc(txId, "TRANSFER", ctx.curp, toCurp, amountCents, "PENDING", now, 0L, "");
        db.collection("transactions").document(txId).set(tx).get();

        // Publish event
        TxEvent ev = new TxEvent();
        ev.txId = txId;
        ev.type = "TRANSFER";
        ev.fromCurp = ctx.curp;
        ev.toCurp = toCurp;
        ev.amountCents = amountCents;
        ev.createdAtEpochMs = now;

        PubSubUtil.publishJson(txPublisher, JsonUtil.toJson(ev), Map.of(
                "type", "TRANSFER",
                "txId", txId
        )).get(10, TimeUnit.SECONDS);

        HttpExchangeUtil.sendJson(ex, 202, Map.of("ok", true, "txId", txId, "status", "PENDING"));
    }

    private void handleUserTransactions(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "GET");
        AuthContext ctx = requireAuth(ex);

        int limit = 50;
        try {
            String l = HttpExchangeUtil.queryParams(ex).getOrDefault("limit", "50");
            limit = Math.max(1, Math.min(500, Integer.parseInt(l)));
        } catch (Exception ignored) {}

        Query q = db.collection("transactions")
                .whereArrayContains("participants", ctx.curp)
                .orderBy("createdAtEpochMs", Query.Direction.DESCENDING)
                .limit(limit);

        List<Map<String,Object>> items = new ArrayList<>();
        for (DocumentSnapshot d : q.get().get().getDocuments()) {
            items.add(publicTx(d.getData()));
        }

        HttpExchangeUtil.sendJson(ex, 200, Map.of("items", items));
    }

    // ---- Admin ----

    private void handleAdminTotal(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "GET");
        AuthContext ctx = requireAuth(ex);
        requireAdmin(ctx);

        long total = 0;
        int users = 0;

        for (DocumentSnapshot d : db.collection("accounts").get().get().getDocuments()) {
            Long bal = d.getLong("balanceCents");
            total = safeAdd(total, bal == null ? 0L : bal);
            users++;
        }

        HttpExchangeUtil.sendJson(ex, 200, Map.of(
                "users", users,
                "totalCents", total,
                "totalMx", MoneyUtil.centsToMx(total)
        ));
    }

    private void handleAdminUsers(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "GET");
        AuthContext ctx = requireAuth(ex);
        requireAdmin(ctx);

        int limit = 200;
        try {
            String l = HttpExchangeUtil.queryParams(ex).getOrDefault("limit", "200");
            limit = Math.max(1, Math.min(2000, Integer.parseInt(l)));
        } catch (Exception ignored) {}

        List<Map<String,Object>> out = new ArrayList<>();
        int count = 0;
        for (DocumentSnapshot d : db.collection("accounts").orderBy("updatedAtEpochMs", Query.Direction.DESCENDING).get().get().getDocuments()) {
            if (count++ >= limit) break;
            String curp = String.valueOf(d.get("curp"));
            long bal = d.getLong("balanceCents") == null ? 0L : d.getLong("balanceCents");
            long updated = d.getLong("updatedAtEpochMs") == null ? 0L : d.getLong("updatedAtEpochMs");
            out.add(Map.of(
                    "curp", curp,
                    "balanceCents", bal,
                    "balanceMx", MoneyUtil.centsToMx(bal),
                    "updatedAtEpochMs", updated
            ));
        }

        HttpExchangeUtil.sendJson(ex, 200, Map.of("items", out));
    }

    private void handleAdminUserTransactions(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "GET");
        AuthContext ctx = requireAuth(ex);
        requireAdmin(ctx);

        Map<String,String> qp = HttpExchangeUtil.queryParams(ex);
        String curp = qp.getOrDefault("curp", "").trim().toUpperCase();
        if (curp.isBlank() || curp.length() != 18) throw new IllegalArgumentException("curp inválido");

        int limit = 100;
        try {
            limit = Math.max(1, Math.min(1000, Integer.parseInt(qp.getOrDefault("limit", "100"))));
        } catch (Exception ignored) {}

        Query q = db.collection("transactions")
                .whereArrayContains("participants", curp)
                .orderBy("createdAtEpochMs", Query.Direction.DESCENDING)
                .limit(limit);

        List<Map<String,Object>> items = new ArrayList<>();
        for (DocumentSnapshot d : q.get().get().getDocuments()) items.add(publicTx(d.getData()));

        HttpExchangeUtil.sendJson(ex, 200, Map.of("items", items));
    }

    private void handleAdminMetrics(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        requireMethod(ex, "GET");
        AuthContext ctx = requireAuth(ex);
        requireAdmin(ctx);

        Map<String,String> qp = HttpExchangeUtil.queryParams(ex);
        int windowHours = parseInt(qp.getOrDefault("windowHours","24"), 24, 1, 720);
        int bucketMinutes = parseInt(qp.getOrDefault("bucketMinutes","60"), 60, 1, 1440);

        long now = Instant.now().toEpochMilli();
        long from = now - (long)windowHours * 3600_000L;

        // Pull confirmed tx in time range (simple approach for class; for huge data you'd pre-aggregate)
        Query q = db.collection("transactions")
                .whereEqualTo("status", "CONFIRMED")
                .whereGreaterThanOrEqualTo("processedAtEpochMs", from)
                .orderBy("processedAtEpochMs", Query.Direction.ASCENDING)
                .limit(5000);

        Map<Long, Bucket> buckets = new TreeMap<>();
        for (DocumentSnapshot d : q.get().get().getDocuments()) {
            Map<String,Object> tx = d.getData();
            if (tx == null) continue;
            long ts = toLong(tx.get("processedAtEpochMs"));
            long bucketStart = (ts / (bucketMinutes * 60_000L)) * (bucketMinutes * 60_000L);

            Bucket b = buckets.computeIfAbsent(bucketStart, k -> new Bucket(bucketStart));
            b.count++;
            b.sumCents = safeAdd(b.sumCents, toLong(tx.get("amountCents")));
        }

        List<Map<String,Object>> points = new ArrayList<>();
        for (Bucket b : buckets.values()) {
            points.add(Map.of(
                    "bucketStartEpochMs", b.start,
                    "count", b.count,
                    "sumCents", b.sumCents,
                    "sumMx", MoneyUtil.centsToMx(b.sumCents)
            ));
        }

        HttpExchangeUtil.sendJson(ex, 200, Map.of(
                "windowHours", windowHours,
                "bucketMinutes", bucketMinutes,
                "points", points
        ));
    }

    // ---- helpers ----

    private static class Bucket {
        long start;
        long count;
        long sumCents;
        Bucket(long s){ start=s; }
    }

    private static void requireMethod(com.sun.net.httpserver.HttpExchange ex, String m) {
        if (!m.equalsIgnoreCase(ex.getRequestMethod())) throw new IllegalArgumentException("Method Not Allowed");
    }

    private static Map<String,Object> txDoc(String txId, String type, String fromCurp, String toCurp, long amountCents, String status,
                                           long createdAt, long processedAt, String reason) {
        return new HashMap<>(Map.of(
                "txId", txId,
                "type", type,
                "fromCurp", fromCurp,
                "toCurp", toCurp,
                "amountCents", amountCents,
                "status", status,
                "createdAtEpochMs", createdAt,
                "processedAtEpochMs", processedAt,
                "reason", reason == null ? "" : reason,
                "participants", List.of(fromCurp, toCurp)
        ));
    }

    private static Map<String,Object> publicTx(Map<String,Object> tx) {
        if (tx == null) return Map.of();
        long amountCents = toLong(tx.get("amountCents"));
        return Map.of(
                "txId", String.valueOf(tx.getOrDefault("txId","")),
                "type", String.valueOf(tx.getOrDefault("type","")),
                "fromCurp", String.valueOf(tx.getOrDefault("fromCurp","")),
                "toCurp", String.valueOf(tx.getOrDefault("toCurp","")),
                "amountCents", amountCents,
                "amountMx", MoneyUtil.centsToMx(amountCents),
                "status", String.valueOf(tx.getOrDefault("status","")),
                "createdAtEpochMs", toLong(tx.get("createdAtEpochMs")),
                "processedAtEpochMs", toLong(tx.get("processedAtEpochMs")),
                "reason", String.valueOf(tx.getOrDefault("reason",""))
        );
    }

    private static long toLong(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number) return ((Number) o).longValue();
        try { return Long.parseLong(String.valueOf(o)); } catch (Exception e) { return 0L; }
    }

    private static long safeAdd(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) throw new IllegalArgumentException("Overflow");
        return r;
    }

    private static int parseInt(String s, int def, int min, int max) {
        try {
            int v = Integer.parseInt(s);
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return def;
        }
    }
}
