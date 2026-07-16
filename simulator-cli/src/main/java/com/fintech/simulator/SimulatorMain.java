package com.fintech.simulator;

import com.fintech.common.util.JsonUtil;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Simulator CLI (requisito #8)
 *
 * Params:
 *  --gateway=http://GATEWAY:8080
 *  --n=50   clientes
 *  --h=6    hilos (1 < h < 9)
 *  --p=500  depósito inicial (MXN)
 *  --t=10   transacciones por minuto por cliente (1 < t < 60)
 *  --password=UserPass123!
 *
 * Ejemplo:
 *  java -jar simulator-cli.jar --gateway=http://34.xx.xx.xx:8080 --n=50 --h=6 --p=500 --t=10
 */
public class SimulatorMain {
    private static final SecureRandom RNG = new SecureRandom();

    public static void main(String[] args) throws Exception {
        Map<String,String> a = parseArgs(args);

        String gateway = a.getOrDefault("gateway", "http://localhost:8080").replaceAll("/+$","");
        int n = Integer.parseInt(a.getOrDefault("n", "20"));
        int h = Integer.parseInt(a.getOrDefault("h", "4"));
        int p = Integer.parseInt(a.getOrDefault("p", "200"));
        int t = Integer.parseInt(a.getOrDefault("t", "10"));
        String password = a.getOrDefault("password", "UserPass123!");

        if (!(h > 1 && h < 9)) throw new IllegalArgumentException("h debe cumplir 1 < h < 9");
        if (!(t > 1 && t < 60)) throw new IllegalArgumentException("t debe cumplir 1 < t < 60");
        if (n < 2) throw new IllegalArgumentException("n debe ser >= 2");

        System.out.println("=== Simulator ===");
        System.out.printf("gateway=%s n=%d h=%d p=%d t=%d%n", gateway, n, h, p, t);

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

        // Create clients
        List<Client> clients = new ArrayList<>();
        for (int i=0;i<n;i++){
            String curp = randomCurp();
            clients.add(new Client(curp, password));
        }

        // Register + deposit
        for (Client c : clients) {
            try { postJson(client, gateway + "/api/auth/register", Map.of("curp", c.curp, "password", c.password), null); }
            catch (Exception ignored) { /* ok si ya existe */ }

            Map<String,Object> login = postJson(client, gateway + "/api/auth/login", Map.of("curp", c.curp, "password", c.password), null);
            c.token = String.valueOf(login.get("token"));

            postJson(client, gateway + "/api/account/deposit", Map.of("amount", p), c.token);
        }
        System.out.println("Clientes listos. Iniciando loop infinito...");

        int totalTxPerMin = n * t;
        double perThread = (double) totalTxPerMin / (double) h;
        long meanSleepMs = Math.max(10, Math.round(60_000.0 / perThread));

        ExecutorService pool = Executors.newFixedThreadPool(h);
        AtomicLong counter = new AtomicLong(0);

        for (int i=0;i<h;i++) {
            int threadId = i+1;
            pool.submit(() -> {
                while (true) {
                    try {
                        int fromIdx = RNG.nextInt(clients.size());
                        int toIdx = RNG.nextInt(clients.size()-1);
                        if (toIdx >= fromIdx) toIdx++;

                        Client from = clients.get(fromIdx);
                        Client to = clients.get(toIdx);

                        int amount = 1 + RNG.nextInt(Math.max(1, p/4)); // 1..p/4
                        Map<String,Object> resp = postJson(client, gateway + "/api/account/transfer",
                                Map.of("toCurp", to.curp, "amount", amount),
                                from.token);

                        long c = counter.incrementAndGet();
                        if (c % 100 == 0) {
                            System.out.printf("[%s] txSent=%d lastTxId=%s%n", Instant.now(), c, resp.get("txId"));
                        }

                    } catch (Exception e) {
                        System.out.printf("[%s][T%d] err=%s%n", Instant.now(), threadId, e.getMessage());
                    }

                    try { Thread.sleep(jitter(meanSleepMs)); } catch (InterruptedException ie) { return; }
                }
            });
        }

        pool.awaitTermination(Long.MAX_VALUE, TimeUnit.DAYS);
    }

    private static long jitter(long mean) {
        double f = 0.5 + RNG.nextDouble(); // 0.5..1.5
        return Math.max(5, Math.round(mean * f));
    }

    private static String randomCurp() {
        // Basado en el ejemplo de generación aleatoria (18 chars) fileciteturn0file1
        String letras = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        String numeros = "0123456789";
        String sexo = "HM";
        String[] entidad = {"AS","BC","BS","CC","CS","CH","CL","CM","DF","DG","GT","GR","HG","JC","MC","MN","MS","NT","NL","OC","PL","QT","QR","SP","SL","SR","TC","TL","TS","VZ","YN","ZS"};

        StringBuilder sb = new StringBuilder(18);
        for (int i=0;i<4;i++) sb.append(letras.charAt(RNG.nextInt(letras.length())));
        for (int i=0;i<6;i++) sb.append(numeros.charAt(RNG.nextInt(numeros.length())));
        sb.append(sexo.charAt(RNG.nextInt(sexo.length())));
        sb.append(entidad[RNG.nextInt(entidad.length)]);
        for (int i=0;i<3;i++) sb.append(letras.charAt(RNG.nextInt(letras.length())));
        for (int i=0;i<2;i++) sb.append(numeros.charAt(RNG.nextInt(numeros.length())));
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> postJson(HttpClient client, String url, Map<String,Object> body, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(body)));
        if (token != null && !token.isBlank()) b.header("Authorization", "Bearer " + token);

        HttpResponse<String> resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        String txt = resp.body() == null ? "" : resp.body();
        Map<String,Object> data;
        try { data = JsonUtil.fromJson(txt, Map.class); } catch (Exception e) { data = Map.of("raw", txt); }

        if (resp.statusCode() >= 400) {
            String msg = String.valueOf(data.getOrDefault("message", data.getOrDefault("error", "HTTP " + resp.statusCode())));
            throw new RuntimeException(msg);
        }
        return data;
    }

    private static Map<String,String> parseArgs(String[] args){
        Map<String,String> m = new HashMap<>();
        for (String a : args) {
            if (a.startsWith("--") && a.contains("=")) {
                int idx = a.indexOf('=');
                m.put(a.substring(2, idx), a.substring(idx+1));
            }
        }
        return m;
    }

    private static class Client {
        final String curp;
        final String password;
        String token;
        Client(String curp, String password){ this.curp = curp; this.password=password; }
    }
}
