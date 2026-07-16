package com.fintech.gateway;

import com.fintech.common.http.BaseHTTPServer;
import com.fintech.common.http.MetricsHandler;
import com.fintech.common.util.Env;
import com.fintech.common.util.HttpExchangeUtil;
import com.sun.net.httpserver.HttpExchange;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * GatewayService
 * - Serves static web UI (/user/, /admin/)
 * - Proxies /api/* to internal services to avoid CORS issues
 *
 * Env:
 *  - PORT=8080
 *  - AUTH_URL=http://10.x.x.x:8081
 *  - ACCOUNT_URLS=http://10.x.x.x:8082,http://10.x.x.x:8082
 */
public class GatewayServiceMain extends BaseHTTPServer {
    private static final String SERVICE_NAME = "GatewayService";
    private final MetricsHandler metrics = new MetricsHandler();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private final String authUrl = Env.require("AUTH_URL");
    private final List<String> accountUrls = parseList(Env.require("ACCOUNT_URLS"));
    private final AtomicInteger rr = new AtomicInteger(0);

    public static void main(String[] args) {
        int port = Env.getInt("PORT", 8080);
        new GatewayServiceMain(port).start();
    }

    public GatewayServiceMain(int port) {
        super(port);
    }

    @Override
    protected void configureContexts() {
        server.createContext("/status", ex -> handleStatus(ex, SERVICE_NAME));
        server.createContext("/internal/metrics", ex -> metrics.handle(this, ex, SERVICE_NAME));

        server.createContext("/", ex -> withErrorHandling(ex, (e, requestId) -> {
            String path = e.getRequestURI().getPath();

            if (path.equals("/") || path.isBlank()) {
                // redirect to /user/
                e.getResponseHeaders().set("Location", "/user/");
                e.sendResponseHeaders(302, -1);
                e.close();
                return;
            }

            if (path.startsWith("/api/")) {
                proxyApi(e);
                return;
            }

            // static
            serveStatic(e, path);
        }));
    }

    private void proxyApi(HttpExchange ex) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            addCommonHeaders(ex);                
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }

        String path = ex.getRequestURI().getPath(); // /api/...
        String query = ex.getRequestURI().getRawQuery();
        String targetBase;
        String targetPath;

        if (path.startsWith("/api/auth/")) {
            targetBase = authUrl;
            targetPath = path.substring("/api".length());
        } else if (path.startsWith("/api/account/") || path.startsWith("/api/admin/")) {
            targetBase = pickAccountUrl();
            targetPath = path.substring("/api".length());
        } else {
            HttpExchangeUtil.sendText(ex, 404, "Not Found");
            return;
        }

        String target = targetBase + targetPath + (query == null ? "" : ("?" + query));

        byte[] body = new byte[0];
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod()) && !"DELETE".equalsIgnoreCase(ex.getRequestMethod())) {
            String b = HttpExchangeUtil.readBodyUtf8(ex, 128_000);
            body = b.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        HttpRequest.Builder rb = HttpRequest.newBuilder()
                .uri(URI.create(target))
                .timeout(Duration.ofSeconds(15));

        String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
        if ("GET".equals(method)) rb.GET();
        else if ("POST".equals(method)) rb.POST(HttpRequest.BodyPublishers.ofByteArray(body));
        else if ("PUT".equals(method)) rb.PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        else if ("DELETE".equals(method)) rb.DELETE();
        else {
            HttpExchangeUtil.sendText(ex, 405, "Method Not Allowed");
            return;
        }

        // Pass-through key headers
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null) rb.header("Authorization", auth);

        String ct = ex.getRequestHeaders().getFirst("Content-Type");
        if (ct != null) rb.header("Content-Type", ct);
        else rb.header("Content-Type", "application/json");

        HttpResponse<byte[]> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray());

        // copy content-type
        String rct = resp.headers().firstValue("content-type").orElse("application/json; charset=utf-8");
        ex.getResponseHeaders().set("Content-Type", rct);

        // security headers
        addCommonHeaders(ex);

        ex.sendResponseHeaders(resp.statusCode(), resp.body().length);
        try (var os = ex.getResponseBody()) {
            os.write(resp.body());
        }
        ex.close();
    }

    private void serveStatic(HttpExchange ex, String path) throws Exception {
        String resourcePath = mapStatic(path);

        if (resourcePath == null) {
            HttpExchangeUtil.sendText(ex, 404, "Not Found");
            return;
        }

        try (InputStream is = GatewayServiceMain.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                HttpExchangeUtil.sendText(ex, 404, "Not Found");
                return;
            }
            byte[] bytes = is.readAllBytes();
            String ct = contentType(resourcePath);
            ex.getResponseHeaders().set("Content-Type", ct);

            // stronger CSP for HTML
            if (ct.startsWith("text/html")) {
                ex.getResponseHeaders().set("Content-Security-Policy",
                        "default-src 'self'; connect-src 'self'; img-src 'self' data:; " +
                        "style-src 'self' 'unsafe-inline'; script-src 'self'; base-uri 'none'; frame-ancestors 'none'");
            }
            addCommonHeaders(ex);

            ex.sendResponseHeaders(200, bytes.length);
            try (var os = ex.getResponseBody()) { os.write(bytes); }
            ex.close();
        }
    }

    private String pickAccountUrl() {
        int idx = Math.floorMod(rr.getAndIncrement(), accountUrls.size());
        return accountUrls.get(idx);
    }

    private static List<String> parseList(String raw) {
        List<String> out = new ArrayList<>();
        for (String s : raw.split(",")) {
            String v = s.trim();
            if (!v.isBlank()) out.add(v);
        }
        if (out.isEmpty()) throw new IllegalArgumentException("ACCOUNT_URLS vacío");
        return out;
    }

    private static String mapStatic(String path) {
        // Normalize
        if (path.endsWith("/")) path += "index.html";

        if (path.startsWith("/user/")) {
            return "/static" + path;
        }
        if (path.startsWith("/admin/")) {
            return "/static" + path;
        }
        if (path.startsWith("/assets/")) {
            return "/static" + path;
        }
        if (path.equals("/favicon.ico")) {
            return "/static/assets/favicon.ico";
        }
        return null;
    }

    private static String contentType(String resource) {
        resource = resource.toLowerCase(Locale.ROOT);
        if (resource.endsWith(".html")) return "text/html; charset=utf-8";
        if (resource.endsWith(".css")) return "text/css; charset=utf-8";
        if (resource.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (resource.endsWith(".svg")) return "image/svg+xml";
        if (resource.endsWith(".png")) return "image/png";
        if (resource.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }
}
