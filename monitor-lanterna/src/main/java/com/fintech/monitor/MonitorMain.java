package com.fintech.monitor;

import com.fintech.common.util.Env;
import com.fintech.common.util.JsonUtil;
import com.googlecode.lanterna.SGR;
import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.graphics.TextGraphics;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import com.googlecode.lanterna.screen.Screen;
import com.googlecode.lanterna.terminal.DefaultTerminalFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Monitor (Lanterna) (requisito #9)
 *
 * Env:
 *  - MONITOR_KEY=<key>
 *  - MONITOR_TARGETS="Gateway@http://10.0.0.1:8080,Auth@http://10.0.0.2:8081,Account-1@http://10.0.0.3:8082,Account-2@http://10.0.0.4:8082,Tx-1@http://10.0.0.5:8083,Tx-2@http://10.0.0.6:8083,Audit@http://10.0.0.7:8084"
 *  - MONITOR_INTERVAL_SEC=3
 *
 * Keys:
 *  - q : salir
 */
public class MonitorMain {

    public static void main(String[] args) throws Exception {
        String monitorKey = Env.get("MONITOR_KEY", "");
        String targetsRaw = Env.require("MONITOR_TARGETS");
        int interval = Env.getInt("MONITOR_INTERVAL_SEC", 3);

        List<Target> targets = parseTargets(targetsRaw);
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        Screen screen = new DefaultTerminalFactory().createScreen();
        screen.startScreen();
        screen.setCursorPosition(null);

        long lastPoll = 0;

        while (true) {
            KeyStroke ks = screen.pollInput();
            if (ks != null && ks.getKeyType() == KeyType.Character) {
                char c = ks.getCharacter();
                if (c == 'q' || c == 'Q') break;
            }

            long now = System.currentTimeMillis();
            if (now - lastPoll >= interval * 1000L) {
                lastPoll = now;
                for (Target t : targets) {
                    try {
                        Map<String,Object> m = getJson(client, t.baseUrl + "/internal/metrics", monitorKey);
                        t.lastOk = true;
                        t.lastError = "";
                        t.lastMetrics = m;
                        t.lastTs = Instant.now().toString();
                    } catch (Exception e) {
                        t.lastOk = false;
                        t.lastError = e.getMessage();
                        t.lastTs = Instant.now().toString();
                    }
                }
            }

            draw(screen, targets, interval);
            Thread.sleep(60);
        }

        screen.stopScreen();
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> getJson(HttpClient client, String url, String monitorKey) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(6))
                .GET();

        if (monitorKey != null && !monitorKey.isBlank()) {
            b.header("X-Monitor-Key", monitorKey);
        }
        HttpResponse<String> resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) throw new RuntimeException("HTTP " + resp.statusCode());
        return JsonUtil.fromJson(resp.body(), Map.class);
    }

    private static void draw(Screen screen, List<Target> targets, int interval) throws Exception {
        screen.clear();
        TextGraphics g = screen.newTextGraphics();
        TerminalSize size = screen.getTerminalSize();

        g.setForegroundColor(TextColor.ANSI.CYAN);
        g.putString(0,0, "Fintech Monitor (Lanterna)  |  interval=" + interval + "s  |  q=salir", SGR.BOLD);

        int y = 2;
        g.setForegroundColor(TextColor.ANSI.WHITE);
        g.putString(0,y++, pad("Servicio", 18) + pad("IP", 16) + pad("ProcCPU%", 10) + pad("SysCPU%", 10) + pad("Mem(MB)", 12) + pad("Uptime(s)", 12) + "Estado");
        g.putString(0,y++, repeat('-', Math.min(size.getColumns(), 120)));

        for (Target t : targets) {
            String ip = getStr(t.lastMetrics, "ip", "-");
            String pcpu = fmtNum(t.lastMetrics, "processCpuPct");
            String scpu = fmtNum(t.lastMetrics, "systemCpuPct");
            long memTotal = getLong(t.lastMetrics, "memTotalBytes", 0);
            long memFree = getLong(t.lastMetrics, "memFreeBytes", 0);
            String mem = memTotal == 0 ? "-" : ((memTotal - memFree) / (1024*1024)) + "/" + (memTotal/(1024*1024));
            long up = getLong(t.lastMetrics, "uptimeMs", 0) / 1000;

            String status = t.lastOk ? "OK" : "DOWN";
            g.setForegroundColor(t.lastOk ? TextColor.ANSI.GREEN : TextColor.ANSI.RED);

            g.putString(0,y, pad(t.name,18) + pad(ip,16) + pad(pcpu,10) + pad(scpu,10) + pad(mem,12) + pad(String.valueOf(up),12) + status);
            y++;

            if (!t.lastOk && t.lastError != null && !t.lastError.isBlank()) {
                g.setForegroundColor(TextColor.ANSI.YELLOW);
                g.putString(2,y++, "err: " + trim(t.lastError, Math.min(90, size.getColumns()-4)));
            }
        }

        y++;
        g.setForegroundColor(TextColor.ANSI.WHITE);
        g.putString(0, Math.min(y, size.getRows()-1), "Última actualización: " + Instant.now());

        screen.refresh();
    }

    private static String fmtNum(Map<String,Object> m, String k){
        if (m == null) return "-";
        Object v = m.get(k);
        if (v == null) return "-";
        try { return String.format(Locale.ROOT, "%.2f", Double.parseDouble(String.valueOf(v))); }
        catch (Exception e) { return String.valueOf(v); }
    }

    private static String getStr(Map<String,Object> m, String k, String def){
        if (m == null) return def;
        Object v = m.get(k);
        return v == null ? def : String.valueOf(v);
    }

    private static long getLong(Map<String,Object> m, String k, long def){
        if (m == null) return def;
        Object v = m.get(k);
        if (v instanceof Number) return ((Number) v).longValue();
        try { return Long.parseLong(String.valueOf(v)); } catch (Exception e) { return def; }
    }

    private static String pad(String s, int n){
        s = s == null ? "" : s;
        if (s.length() >= n) return s.substring(0,n-1) + " ";
        return s + " ".repeat(n - s.length());
    }

    private static String repeat(char c, int n){
        return String.valueOf(c).repeat(Math.max(0,n));
    }

    private static String trim(String s, int max){
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0,max-3) + "...";
    }

    private static List<Target> parseTargets(String raw){
        List<Target> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (p.isBlank()) continue;
            String[] sp = p.split("@",2);
            if (sp.length != 2) throw new IllegalArgumentException("Formato inválido en MONITOR_TARGETS: " + p);
            out.add(new Target(sp[0].trim(), sp[1].trim().replaceAll("/+$","")));
        }
        return out;
    }

    private static class Target {
        final String name;
        final String baseUrl;
        boolean lastOk = false;
        String lastError = "";
        String lastTs = "";
        Map<String,Object> lastMetrics = null;

        Target(String name, String baseUrl){
            this.name = name; this.baseUrl = baseUrl;
        }
    }
}
