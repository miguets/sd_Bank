package com.fintech.common.util;

import com.fintech.common.model.ApiError;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public final class HttpExchangeUtil {
    private HttpExchangeUtil(){}

    public static String readBodyUtf8(HttpExchange ex, int maxBytes) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            byte[] buf = is.readNBytes(maxBytes + 1);
            if (buf.length > maxBytes) throw new IllegalArgumentException("Body demasiado grande");
            return new String(buf, StandardCharsets.UTF_8);
        }
    }

    public static void sendText(HttpExchange ex, int code, String text) throws IOException {
        byte[] bytes = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        ex.close();
    }

    public static void sendJson(HttpExchange ex, int code, Object obj) throws IOException {
        String json = JsonUtil.toJson(obj);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        ex.close();
    }

    public static Map<String,String> queryParams(HttpExchange ex) {
        String q = ex.getRequestURI().getRawQuery();
        Map<String,String> out = new HashMap<>();
        if (q == null || q.isBlank()) return out;
        for (String part : q.split("&")) {
            if (part.isBlank()) continue;
            String[] kv = part.split("=", 2);
            String k = urlDecode(kv[0]);
            String v = kv.length > 1 ? urlDecode(kv[1]) : "";
            out.put(k, v);
        }
        return out;
    }

    private static String urlDecode(String s){
        try { return URLDecoder.decode(s, StandardCharsets.UTF_8); }
        catch (Exception e) { return s; }
    }
}
