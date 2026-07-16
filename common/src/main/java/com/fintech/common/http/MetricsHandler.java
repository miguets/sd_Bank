package com.fintech.common.http;

import com.fintech.common.gcp.NetUtil;
import com.fintech.common.gcp.SecretProvider;
import com.fintech.common.util.Env;
import com.fintech.common.util.HttpExchangeUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.management.OperatingSystemMXBean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.Map;

public class MetricsHandler {
    private static final Logger log = LoggerFactory.getLogger(MetricsHandler.class);

    public void handle(Object service, HttpExchange ex, String serviceName) throws java.io.IOException {
        // Protect with monitor key
        String requiredKey;
        try {
            requiredKey = SecretProvider.getSecretOrEnv("MONITOR_KEY");
        } catch (Exception e) {
            requiredKey = Env.get("MONITOR_KEY_FALLBACK", ""); // allow local dev if needed
        }
        String got = ex.getRequestHeaders().getFirst("X-Monitor-Key");
        if (requiredKey != null && !requiredKey.isBlank()) {
            if (got == null || !got.equals(requiredKey)) {
                HttpExchangeUtil.sendText(ex, 403, "Forbidden");
                return;
            }
        }

        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        long now = Instant.now().toEpochMilli();

        double proc = -1;
        double sys = -1;
        try {
            OperatingSystemMXBean os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            proc = os.getProcessCpuLoad() * 100.0;
            sys = os.getSystemCpuLoad() * 100.0;
        } catch (Exception ignored) {}

        Runtime rt = Runtime.getRuntime();
        long memTotal = rt.totalMemory();
        long memFree = rt.freeMemory();

        String ip = NetUtil.bestEffortIp();
        String instance = Env.get("INSTANCE_NAME", java.net.InetAddress.getLocalHost().getHostName());

        HttpExchangeUtil.sendJson(ex, 200, Map.of(
                "service", serviceName,
                "instance", instance,
                "ip", ip,
                "tsEpochMs", now,
                "uptimeMs", uptimeMs,
                "processCpuPct", round2(proc),
                "systemCpuPct", round2(sys),
                "memTotalBytes", memTotal,
                "memFreeBytes", memFree
        ));
    }

    private static double round2(double v){
        if (Double.isNaN(v) || Double.isInfinite(v) || v < 0) return -1;
        return Math.round(v * 100.0) / 100.0;
    }
}
