package com.fintech.auth;

import com.fintech.common.gcp.FirestoreStore;
import com.fintech.common.gcp.SecretProvider;
import com.fintech.common.http.BaseHTTPServer;
import com.fintech.common.http.MetricsHandler;
import com.fintech.common.model.UserRecord;
import com.fintech.common.util.Env;
import com.fintech.common.util.HttpExchangeUtil;
import com.fintech.common.util.JwtUtil;
import com.fintech.common.util.JsonUtil;
import com.fintech.common.util.PasswordUtil;
import com.google.cloud.firestore.DocumentSnapshot;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * AuthService
 * - register: POST /auth/register {curp,password}
 * - login:    POST /auth/login    {curp,password}
 * - validate: GET  /auth/validate (Authorization: Bearer ...)
 *
 * Storage: Firestore collection "users"
 *
 * Env:
 *  - PORT=8081
 *  - JWT_SECRET or SECRET_JWT_SECRET (Secret Manager version path)
 *  - JWT_TTL_SECONDS=3600
 *  - ADMIN_CURP, ADMIN_PASSWORD  (bootstrap admin on startup)
 *  - MONITOR_KEY or SECRET_MONITOR_KEY (for /internal/metrics)
 */
public class AuthServiceMain extends BaseHTTPServer {
    private static final String SERVICE_NAME = "AuthService";
    private final MetricsHandler metrics = new MetricsHandler();

    public static void main(String[] args) {
        int port = Env.getInt("PORT", 8081);
        AuthServiceMain svc = new AuthServiceMain(port);
        svc.bootstrapAdmin();
        svc.start();
    }

    public AuthServiceMain(int port) {
        super(port);
    }

    @Override
    protected void configureContexts() {
        server.createContext("/status", ex -> handleStatus(ex, SERVICE_NAME));
        server.createContext("/internal/metrics", ex -> metrics.handle(this, ex, SERVICE_NAME));

        server.createContext("/auth/register", ex -> withErrorHandling(ex, this::handleRegister));
        server.createContext("/auth/login", ex -> withErrorHandling(ex, this::handleLogin));
        server.createContext("/auth/validate", ex -> withErrorHandling(ex, this::handleValidate));
    }

    private void handleRegister(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            HttpExchangeUtil.sendText(ex, 405, "Method Not Allowed");
            return;
        }

        String body = HttpExchangeUtil.readBodyUtf8(ex, 32_000);
        @SuppressWarnings("unchecked")
        Map<String,Object> req = JsonUtil.fromJson(body, Map.class);

        String curp = String.valueOf(req.getOrDefault("curp","")).trim().toUpperCase();
        String password = String.valueOf(req.getOrDefault("password",""));

        validateCurp(curp);
        validatePassword(password);

        var db = FirestoreStore.db();

        DocumentSnapshot existing = db.collection("users").document(curp).get().get();
        if (existing.exists()) throw new IllegalArgumentException("El usuario ya existe");

        UserRecord u = new UserRecord();
        u.curp = curp;
        u.saltB64 = PasswordUtil.newSaltB64();
        u.passwordHashB64 = PasswordUtil.hashPasswordB64(password.toCharArray(), u.saltB64);
        u.role = "USER";
        u.createdAtEpochMs = Instant.now().toEpochMilli();

        db.collection("users").document(curp).set(u).get();

        // Ensure account doc exists (balance 0)
        Map<String,Object> acct = new HashMap<>();
        acct.put("curp", curp);
        acct.put("balanceCents", 0L);
        acct.put("updatedAtEpochMs", Instant.now().toEpochMilli());
        db.collection("accounts").document(curp).set(acct).get();

        HttpExchangeUtil.sendJson(ex, 201, Map.of("ok", true));
    }

    private void handleLogin(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            HttpExchangeUtil.sendText(ex, 405, "Method Not Allowed");
            return;
        }

        String body = HttpExchangeUtil.readBodyUtf8(ex, 32_000);
        @SuppressWarnings("unchecked")
        Map<String,Object> req = JsonUtil.fromJson(body, Map.class);

        String curp = String.valueOf(req.getOrDefault("curp","")).trim().toUpperCase();
        String password = String.valueOf(req.getOrDefault("password",""));

        validateCurp(curp);
        validatePassword(password);

        var db = FirestoreStore.db();
        DocumentSnapshot snap = db.collection("users").document(curp).get().get();
        if (!snap.exists()) throw new IllegalArgumentException("Credenciales inválidas");

        UserRecord u = snap.toObject(UserRecord.class);
        if (u == null) throw new IllegalArgumentException("Credenciales inválidas");

        boolean ok = PasswordUtil.verify(password.toCharArray(), u.saltB64, u.passwordHashB64);
        if (!ok) throw new IllegalArgumentException("Credenciales inválidas");

        String secret = SecretProvider.getSecretOrEnv("JWT_SECRET");
        long ttl = Env.getLong("JWT_TTL_SECONDS", 3600);

        String token = JwtUtil.sign(new HashMap<>(Map.of(
                "curp", u.curp,
                "role", u.role
        )), secret, ttl);

        HttpExchangeUtil.sendJson(ex, 200, Map.of(
                "token", token,
                "role", u.role,
                "expiresIn", ttl
        ));
    }

    private void handleValidate(com.sun.net.httpserver.HttpExchange ex, String requestId) throws Exception {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            HttpExchangeUtil.sendText(ex, 405, "Method Not Allowed");
            return;
        }
        var ctx = requireAuth(ex);
        HttpExchangeUtil.sendJson(ex, 200, Map.of("curp", ctx.curp, "role", ctx.role));
    }

private void bootstrapAdmin() {
    String adminCurp = Env.get("ADMIN_CURP", "").trim().toUpperCase();
    String adminPwd  = Env.get("ADMIN_PASSWORD", "");

    if (adminCurp.isBlank() || adminPwd.isBlank()) {
        log.warn("ADMIN_CURP/ADMIN_PASSWORD no configurados. No se creará admin bootstrap.");
        return;
    }

    validateCurp(adminCurp);

    try {
        var db  = FirestoreStore.db();
        var col = db.collection("users");

        // 1) Intento docId = CURP
        var docRef = col.document(adminCurp);
        var snap   = docRef.get().get();

        // 2) Fallback: buscar por campo curp si no existe como docId
        if (!snap.exists()) {
            var q = col.whereEqualTo("curp", adminCurp).limit(1).get().get();
            if (!q.isEmpty()) {
                snap = q.getDocuments().get(0);
                docRef = snap.getReference();
            }
        }

        boolean existed = snap.exists();

        String saltB64 = existed ? snap.getString("saltB64") : null;
        if (saltB64 == null || saltB64.isBlank()) {
            byte[] salt = new byte[16];
            new java.security.SecureRandom().nextBytes(salt);
            saltB64 = java.util.Base64.getEncoder().encodeToString(salt);
        }

        String hashB64 = PasswordUtil.hashPasswordB64(adminPwd.toCharArray(), saltB64);

        java.util.Map<String, Object> patch = new java.util.HashMap<>();
        patch.put("curp", adminCurp);
        patch.put("role", "ADMIN");
        patch.put("saltB64", saltB64);
        patch.put("passwordHashB64", hashB64);

        docRef.set(patch, com.google.cloud.firestore.SetOptions.merge()).get();

        if (existed) log.info("Admin bootstrap actualizado (force): " + adminCurp);
        else         log.info("Admin bootstrap creado: " + adminCurp);

    } catch (Exception e) {
        log.error("Error creando/actualizando admin bootstrap", e);
    }
}


    private static void validateCurp(String curp) {
        if (curp == null || curp.length() != 18) throw new IllegalArgumentException("CURP debe tener 18 caracteres");
        if (!curp.matches("[A-Z0-9]{18}")) throw new IllegalArgumentException("CURP inválida (A-Z0-9)");
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 8) throw new IllegalArgumentException("Contraseña mínima de 8 caracteres");
        if (password.length() > 72) throw new IllegalArgumentException("Contraseña demasiado larga");
    }
}
