package com.fintech.common.gcp;

import com.fintech.common.util.Env;
import com.google.cloud.secretmanager.v1.AccessSecretVersionResponse;
import com.google.cloud.secretmanager.v1.SecretManagerServiceClient;
import com.google.cloud.secretmanager.v1.SecretVersionName;

public final class SecretProvider {
    private SecretProvider(){}

    /**
     * Reads secret value from:
     * 1) env var if present (e.g., JWT_SECRET, MONITOR_KEY)
     * 2) Secret Manager if SECRET_<NAME> is present with format: projects/<project>/secrets/<name>/versions/<ver>
     *
     * Example:
     *   export SECRET_JWT_SECRET=projects/123/secrets/jwt-secret/versions/1
     */
    public static String getSecretOrEnv(String envKey) {
        String direct = System.getenv(envKey);
        if (direct != null && !direct.isBlank()) return direct.trim();

        String smRef = System.getenv("SECRET_" + envKey);
        if (smRef == null || smRef.isBlank()) {
            throw new IllegalStateException("Missing secret/env: " + envKey + " (set env " + envKey + " or SECRET_" + envKey + ")");
        }
        return readSecretVersion(smRef.trim());
    }

    private static String readSecretVersion(String fullVersionName) {
        try (SecretManagerServiceClient client = SecretManagerServiceClient.create()) {
            SecretVersionName name = SecretVersionName.parse(fullVersionName);
            AccessSecretVersionResponse resp = client.accessSecretVersion(name);
            return resp.getPayload().getData().toStringUtf8();
        } catch (Exception e) {
            throw new IllegalStateException("Secret Manager read failed for: " + fullVersionName, e);
        }
    }
}
