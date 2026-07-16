package com.fintech.common.util;

import com.google.gson.reflect.TypeToken;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

public final class JwtUtil {
    private JwtUtil(){}

    private static final Type MAP_TYPE = new TypeToken<Map<String,Object>>(){}.getType();

    public static String sign(Map<String,Object> payload, String secret, long ttlSeconds){
        try {
            long now = Instant.now().getEpochSecond();
            payload.put("iat", now);
            payload.put("exp", now + ttlSeconds);

            String headerJson = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
            String payloadJson = JsonUtil.toJson(payload);

            String header = b64url(headerJson.getBytes(StandardCharsets.UTF_8));
            String body = b64url(payloadJson.getBytes(StandardCharsets.UTF_8));
            String signingInput = header + "." + body;

            byte[] sig = hmacSha256(signingInput.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8));
            return signingInput + "." + b64url(sig);
        } catch (Exception e) {
            throw new RuntimeException("JWT sign failed", e);
        }
    }

    public static Map<String,Object> verify(String token, String secret){
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) throw new IllegalArgumentException("token inválido");
            String signingInput = parts[0] + "." + parts[1];

            byte[] expected = hmacSha256(signingInput.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8));
            byte[] got = b64urlDecode(parts[2]);

            if (!constantTimeEquals(expected, got)) throw new IllegalArgumentException("firma inválida");

            String payloadJson = new String(b64urlDecode(parts[1]), StandardCharsets.UTF_8);
            @SuppressWarnings("unchecked")
            Map<String,Object> payload = JsonUtil.fromJson(payloadJson, Map.class);

            long now = Instant.now().getEpochSecond();
            Object expObj = payload.get("exp");
            long exp = expObj instanceof Number ? ((Number) expObj).longValue() : Long.parseLong(String.valueOf(expObj));
            if (now > exp) throw new IllegalArgumentException("token expirado");

            return payload;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("token inválido");
        }
    }

    private static byte[] hmacSha256(byte[] data, byte[] key) throws Exception{
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static String b64url(byte[] b){
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] b64urlDecode(String s){
        return Base64.getUrlDecoder().decode(s);
    }

    private static boolean constantTimeEquals(byte[] a, byte[] b){
        if (a == null || b == null || a.length != b.length) return false;
        int r=0;
        for (int i=0;i<a.length;i++) r |= a[i] ^ b[i];
        return r==0;
    }
}
