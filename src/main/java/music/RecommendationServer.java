package music;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class RecommendationServer implements AutoCloseable {
    private final RecommendationMetrics metrics;
    private final HttpServer server;
    private final ThreadPoolExecutor workers;

    private RecommendationServer(HttpServer server, int defaultLimit, int defaultMaxPerArtist) {
        metrics = new RecommendationMetrics(Instant.now().getEpochSecond(), defaultLimit, defaultMaxPerArtist);
        this.server = server;
        workers = newWorkers(metrics);
        server.setExecutor(workers);
    }

    static ThreadPoolExecutor newWorkers(RecommendationMetrics metrics) {
        return new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32),
                (task, pool) -> {
                    if (!pool.isShutdown()) {
                        metrics.recordCallerRun();
                        task.run();
                    }
                });
    }

    int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        stop(0);
    }

    void stop(int graceSeconds) {
        server.stop(graceSeconds);
        workers.shutdownNow();
    }

    static RecommendationServer start(Recommender model, int port, int defaultLimit) throws IOException {
        return start(model, port, defaultLimit, Map.of());
    }

    static RecommendationServer start(Recommender model, int port, int defaultLimit,
                                      Map<String, Set<String>> hiddenByListener) throws IOException {
        return start(model, port, defaultLimit, 0, hiddenByListener);
    }

    static RecommendationServer start(Recommender model, int port, int defaultLimit, int defaultMaxPerArtist,
                                      Map<String, Set<String>> hiddenByListener) throws IOException {
        Map<String, Set<String>> copied = new HashMap<>();
        hiddenByListener.forEach((listener, ids) -> {
            var hidden = Set.copyOf(ids);
            model.validateHiddenTracks(hidden);
            copied.put(listener, hidden);
        });
        var feedback = Map.copyOf(copied);
        var feedbackSizes = feedback.values().stream().filter(ids -> !ids.isEmpty())
                .mapToLong(Set::size).summaryStatistics();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        var service = new RecommendationServer(server, defaultLimit, defaultMaxPerArtist);
        int rankingCap = defaultMaxPerArtist == 0 ? Integer.MAX_VALUE : defaultMaxPerArtist;
        String versionJson = "{\"revision\":" + RecommendationJson.quote(Main.revision()) + "}";
        server.createContext("/", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                String method = exchange.getRequestMethod();
                boolean readiness = path.equals("/ready");
                if (!readiness && !path.equals("/version") && !path.equals("/metrics")
                        && !path.equals("/recommendations")) {
                    reply(exchange, 404, "{\"error\":\"Unknown path\"}");
                } else if (!method.equals("GET") && !(readiness && method.equals("HEAD"))) {
                    exchange.getResponseHeaders().set("Allow", readiness ? "GET, HEAD" : "GET");
                    reply(exchange, 405, readiness ? "{\"error\":\"GET or HEAD required\"}" : "{\"error\":\"GET required\"}");
                } else if (path.equals("/metrics")) {
                    reply(exchange, 200, "text/plain; version=0.0.4; charset=utf-8",
                            service.metrics.render(model, feedbackSizes.getSum(), feedbackSizes.getCount(),
                                    service.workers.getQueue().size(), service.workers.getActiveCount()));
                } else if (path.equals("/version")) {
                    reply(exchange, 200, versionJson);
                } else if (readiness) {
                    reply(exchange, 200, "{\"status\":\"ready\"}");
                } else {
                    service.handle(exchange, model, defaultLimit, rankingCap, feedback);
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        return service;
    }

    private void handle(HttpExchange exchange, Recommender model, int limit, int maxPerArtist,
                        Map<String, Set<String>> hiddenByListener) throws IOException {
        long started = System.nanoTime();
        int status;
        String result;
        int pickCount = 0;
        String user = null;
        List<String> seeds = new ArrayList<>();
        String query = exchange.getRequestURI().getRawQuery();
        try {
            if (query != null) {
                Set<String> seen = new HashSet<>();
                for (String field : query.split("&")) {
                    if (field.isEmpty()) continue;
                    String[] parts = field.split("=", 2);
                    String name = decodeQueryComponent(parts[0]);
                    if (!name.equals("seed-track") && !seen.add(name)) {
                        throw new IllegalArgumentException("Duplicate query parameter '" + name + "'");
                    }
                    String value = parts.length == 2 ? decodeQueryComponent(parts[1]) : "";
                    switch (name) {
                        case "user" -> user = MusicData.parseListenerId(value);
                        case "seed-track" -> seeds.add(value);
                        case "limit" -> limit = parseInteger("limit", value);
                        case "max-per-artist" -> maxPerArtist = parseInteger("max-per-artist", value);
                        default -> throw new IllegalArgumentException("Unknown query parameter '" + name + "'");
                    }
                }
            }
            Set<String> hidden = user == null ? Set.of() : hiddenByListener.getOrDefault(user, Set.of());
            var picks = model.recommendWithValidatedFeedback(user, limit, maxPerArtist, hidden, seeds);
            pickCount = picks.size();
            result = RecommendationJson.encode(picks);
            status = 200;
        } catch (IllegalArgumentException e) {
            result = "{\"error\":" + RecommendationJson.quote(e.getMessage()) + "}";
            status = 400;
        }
        metrics.record(status, pickCount, System.nanoTime() - started);
        reply(exchange, status, result);
    }

    private static String decodeQueryComponent(String raw) {
        if (raw.indexOf('%') < 0) return raw.replace('+', ' ');
        StringBuilder decoded = new StringBuilder(raw.length());
        ByteBuffer bytes = ByteBuffer.allocate(raw.length() / 3);
        var utf8 = StandardCharsets.UTF_8.newDecoder();
        for (int i = 0; i < raw.length();) {
            char c = raw.charAt(i);
            if (c != '%') {
                decoded.append(c == '+' ? ' ' : c);
                i++;
                continue;
            }
            // The request URI has already checked the syntax of each percent escape.
            bytes.clear();
            do {
                bytes.put((byte) Integer.parseInt(raw, i + 1, i + 3, 16));
                i += 3;
            } while (i < raw.length() && raw.charAt(i) == '%');
            try {
                decoded.append(utf8.decode(bytes.flip()));
            } catch (CharacterCodingException error) {
                throw new IllegalArgumentException("Query parameter contains invalid UTF-8", error);
            }
        }
        return decoded.toString();
    }

    private static int parseInteger(String parameter, String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(parameter + " requires a positive integer");
        }
    }

    private static void reply(HttpExchange exchange, int status, String json) throws IOException {
        reply(exchange, status, "application/json; charset=utf-8", json);
    }

    private static void reply(HttpExchange exchange, int status, String contentType, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Content-Type", contentType);
        if (exchange.getRequestMethod().equals("HEAD")) {
            exchange.getResponseHeaders().set("Content-Length", Integer.toString(body.length));
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}
