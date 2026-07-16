package com.fintech.common.gcp;

import com.fintech.common.util.Env;
import com.fintech.common.util.JsonUtil;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageOptions;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.UUID;

public class GcsLogWriter {
    private final Storage storage = StorageOptions.getDefaultInstance().getService();
    private final String bucket = Env.get("GCS_LOG_BUCKET", "");

    public void write(String category, Object obj) {
        if (bucket == null || bucket.isBlank()) return; // optional
        String json = JsonUtil.toJson(obj);

        ZonedDateTime z = ZonedDateTime.now(ZoneOffset.UTC);
        String path = String.format("logs/%s/%04d/%02d/%02d/%d-%s.json",
                safe(category),
                z.getYear(), z.getMonthValue(), z.getDayOfMonth(),
                Instant.now().toEpochMilli(),
                UUID.randomUUID().toString().replace("-", "")
        );

        BlobInfo info = BlobInfo.newBuilder(bucket, path)
                .setContentType("application/json; charset=utf-8")
                .build();
        storage.create(info, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String safe(String s){
        if (s == null) return "unknown";
        return s.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
