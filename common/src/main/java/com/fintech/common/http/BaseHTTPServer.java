package com.fintech.common.http;

import com.fintech.common.gcp.SecretProvider;
import com.fintech.common.model.ApiError;
import com.fintech.common.util.Env;
import com.fintech.common.util.HttpExchangeUtil;
import com.fintech.common.util.JwtUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

public abstract class BaseHTTPServer {
    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final HttpServer server;
    protected final int port;

    protected BaseHTTPServer(int port) {
        try {
            this.port = port;
            this.server = HttpServer.create(new InetSocketAddress(port), 0);
            int threads = Env.getInt("HTTP_THREADS", 32);
            server.setExecutor(Executors.newFixedThreadPool(threads));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    protected abstract void configureContexts();

    public void start() {
        configureContexts();
        server.start();
        log.info("Started {} on port {}", getClass().getSimpleName(), port);
    }

    // ---- helpers ----

    @FunctionalInterface
    public interface HandlerBody {
        void run(HttpExchange ex, String requestId) throws Exception;
    }

    protected void withErrorHandling(HttpExchange ex, HandlerBody body) throws IOException {
        String requestId = UUID.randomUUID().toString();
        ex.getResponseHeaders().set("X-Request-Id", requestId);

        addCommonHeaders(ex);

        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            HttpExchangeUtil.sendText(ex, 204, "");
            return;
        }

        try {
            body.run(ex, requestId);
        } catch (IllegalArgumentException iae) {
            HttpExchangeUtil.sendJson(ex, 400, new ApiError("BAD_REQUEST", iae.getMessage(), requestId));
        } catch (SecurityException se) {
            HttpExchangeUtil.sendJson(ex, 403, new ApiError("FORBIDDEN", se.getMessage(), requestId));
        } catch (Exception e) {
            log.error("Unhandled error requestId={}", requestId, e);
            HttpExchangeUtil.sendJson(ex, 500, new ApiError("INTERNAL", "Error interno", requestId));
        }
    }

    protected void addCommonHeaders(HttpExchange ex) {
        // CORS (safe default; gateway normally avoids CORS)
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET,POST,PUT,DELETE,OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Authorization,Content-Type,X-Monitor-Key");
        ex.getResponseHeaders().set("Access-Control-Max-Age", "600");

        // Security headers
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("X-Frame-Options", "DENY");
        ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
    }

    protected void handleStatus(HttpExchange ex, String serviceName) throws IOException {
        withErrorHandling(ex, (e, requestId) -> {
            HttpExchangeUtil.sendJson(e, 200, Map.of(
                    "ok", true,
                    "service", serviceName,
                    "now", Instant.now().toString(),
                    "port", port
            ));
        });
    }

    protected AuthContext requireAuth(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) throw new SecurityException("Falta token");
        String token = auth.substring("Bearer ".length()).trim();

        String secret = SecretProvider.getSecretOrEnv("JWT_SECRET");
        Map<String,Object> payload = JwtUtil.verify(token, secret);

        String curp = String.valueOf(payload.getOrDefault("curp", "")).trim().toUpperCase();
        String role = String.valueOf(payload.getOrDefault("role", "USER")).trim().toUpperCase();
        if (curp.isBlank()) throw new SecurityException("Token inválido (curp)");
        return new AuthContext(curp, role);
    }

    protected void requireAdmin(AuthContext ctx) {
        if (ctx == null || ctx.role == null || !"ADMIN".equalsIgnoreCase(ctx.role)) {
            throw new SecurityException("Requiere rol ADMIN");
        }
    }
}
