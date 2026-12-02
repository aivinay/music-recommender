package music;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class RecommendationServer implements AutoCloseable {
    private final RecommendationMetrics metrics = new RecommendationMetrics();
    private final HttpServer server;
    private final ThreadPoolExecutor workers;

    private RecommendationServer(HttpServer server) {
        this.server = server;
        workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.CallerRunsPolicy());
        server.setExecutor(workers);
    }

    int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
    }

    static RecommendationServer start(Recommender model, int port, int defaultLimit) throws IOException {
        return start(model, port, defaultLimit, Map.of());
    }

    static RecommendationServer start(Recommender model, int port, int defaultLimit,
                                      Map<String, Set<String>> hiddenByListener) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        var service = new RecommendationServer(server);
        String versionJson = "{\"revision\":" + quote(Main.revision()) + "}";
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
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
                    reply(exchange, 200, "text/plain; version=0.0.4; charset=utf-8",
                            service.metrics.render(model.trackCount(), model.listeningRowCount()));
                } else if (path.equals("/version")) {
                    reply(exchange, 200, versionJson);
                } else if (readiness) {
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
                    reply(exchange, 200, "{\"status\":\"ready\"}");
                } else {
                    service.handle(exchange, model, defaultLimit, hiddenByListener);
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        return service;
    }

    private void handle(HttpExchange exchange, Recommender model, int limit,
                               Map<String, Set<String>> hiddenByListener) throws IOException {
        long started = System.nanoTime();
        int status;
        String result;
        String user = null;
        int maxPerArtist = Integer.MAX_VALUE;
        List<String> seeds = new ArrayList<>();
        String query = exchange.getRequestURI().getRawQuery();
        try {
            if (query != null) {
                Set<String> seen = new HashSet<>();
                for (String field : query.split("&")) {
                    if (field.isEmpty()) continue;
                    String[] parts = field.split("=", 2);
                    String name = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                    if (!name.equals("seed-track") && !seen.add(name)) {
                        throw new IllegalArgumentException("Duplicate query parameter '" + name + "'");
                    }
                    String value = parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
                    switch (name) {
                        case "user" -> user = MusicData.parseRecommendationListener(value);
                        case "seed-track" -> seeds.add(value);
                        case "limit" -> limit = parseInteger("limit", value);
                        case "max-per-artist" -> maxPerArtist = parseInteger("max-per-artist", value);
                        default -> throw new IllegalArgumentException("Unknown query parameter '" + name + "'");
                    }
                }
            }
            Set<String> hidden = user == null ? Set.of() : hiddenByListener.getOrDefault(user, Set.of());
            result = json(model.recommend(user, limit, maxPerArtist, hidden, seeds));
            status = 200;
        } catch (IllegalArgumentException e) {
            result = "{\"error\":" + quote(e.getMessage()) + "}";
            status = 400;
        }
        metrics.record(status, System.nanoTime() - started);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        reply(exchange, status, result);
    }

    private static int parseInteger(String parameter, String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(parameter + " requires a positive integer");
        }
    }

    private static String json(List<Recommender.Recommendation> picks) {
        var result = new StringJoiner(",", "{\"recommendations\":[", "]}");
        for (var pick : picks) {
            Track track = pick.track();
            result.add("{\"id\":" + quote(track.id()) + ",\"title\":" + quote(track.title())
                    + ",\"artist\":" + quote(track.artist()) + ",\"genre\":" + quote(track.genre())
                    + ",\"score\":" + pick.score() + ",\"explanation\":" + quote(pick.reason()) + "}");
        }
        return result.toString();
    }

    private static String quote(String value) {
        var result = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            if (ch == '"' || ch == '\\') result.append('\\');
            if (ch < 0x20) result.append(String.format("\\u%04x", (int) ch));
            else result.append(ch);
        }
        return result.append('"').toString();
    }

    private static void reply(HttpExchange exchange, int status, String json) throws IOException {
        reply(exchange, status, "application/json; charset=utf-8", json);
    }

    private static void reply(HttpExchange exchange, int status, String contentType, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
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
