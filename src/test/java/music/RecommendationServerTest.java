package music;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class RecommendationServerTest {
    public static void main(String[] args) throws Exception {
        var model = new Recommender(MusicData.load(Path.of("examples/tracks.tsv"), Path.of("examples/listens.tsv")));
        try (var server = RecommendationServer.start(model, 0, 5)) {
            var client = HttpClient.newHttpClient();
            assertServiceEndpoints(client, server.port());
            assertMetrics(client, server.port(), 0, 0, 14, 24);
            var maya = request(client, server.port(), "?user=maya&limit=3");
            var theo = request(client, server.port(), "?user=theo&limit=1");
            assertRanking(maya.get(10, TimeUnit.SECONDS), model.recommend("maya", 3));
            assertRanking(theo.get(10, TimeUnit.SECONDS), model.recommend("theo", 1));

            assertBadRequest(client, server.port(), "?user=maya&limti=1", "Unknown query parameter 'limti'");
            assertBadRequest(client, server.port(), "?user=maya&bad%22name=x", "Unknown query parameter 'bad\\\"name'");
            assertMetrics(client, server.port(), 2, 2, 14, 24);
            assertMetrics(client, server.port(), 2, 2, 14, 24);
            for (String repeated : List.of("limit=1&limit=3", "limit=3&limit=1", "limit=1&%6cimit=1")) {
                assertBadRequest(client, server.port(), "?user=maya&" + repeated, "Duplicate query parameter 'limit'");
            }
            assertBadRequest(client, server.port(), "?user=maya&user=theo", "Duplicate query parameter 'user'");
            assertBadRequest(client, server.port(), "?user=maya&max-per-artist=1&max-per-artist=2",
                    "Duplicate query parameter 'max-per-artist'");
            for (String padded : List.of("%20maya", "maya+", "%E2%80%83maya")) {
                assertBadRequest(client, server.port(), "?user=" + padded, "User ID must not have leading or trailing whitespace");
            }
            for (String delimiter : List.of("%09", "%0D", "%0A")) {
                assertBadRequest(client, server.port(), "?user=ma" + delimiter + "ya",
                        "User ID must not contain tabs or line breaks");
            }
            var encoded = request(client, server.port(), "?user=maya&%6cimit=1");
            assertRanking(encoded.get(10, TimeUnit.SECONDS), model.recommend("maya", 1));

            var favorites = List.of("t01", "t04");
            var seeded = request(client, server.port(), "?user=new&seed-track=t01&seed-track=t04");
            assertRanking(seeded.get(10, TimeUnit.SECONDS),
                    model.recommend("new", 5, Integer.MAX_VALUE, Set.of(), favorites));
            var capped = request(client, server.port(), "?user=new&limit=14&max-per-artist=1");
            assertRanking(capped.get(10, TimeUnit.SECONDS), model.recommend("new", 14, 1));
            var combined = request(client, server.port(), "?user=new&limit=14&max-per-artist=1&seed-track=t01&seed-track=t04");
            assertRanking(combined.get(10, TimeUnit.SECONDS), model.recommend("new", 14, 1, Set.of(), favorites));
            for (String cap : List.of("", "three", "2147483648")) {
                assertBadRequest(client, server.port(), "?user=new&max-per-artist=" + cap, "max-per-artist requires a positive integer");
            }
            for (String cap : List.of("0", "-1")) {
                assertBadRequest(client, server.port(), "?user=new&max-per-artist=" + cap, "Maximum tracks per artist must be at least 1");
            }
            assertBadRequest(client, server.port(), "?user=new&seed-track=absent", "Unknown seed track ID 'absent'");
            assertBadRequest(client, server.port(), "?user=new&seed-track=", "Unknown seed track ID ''");
            assertRanking(request(client, server.port(), "?user=new").get(10, TimeUnit.SECONDS), model.recommend("new", 5));

            for (String query : new String[]{"", "?limit=1", "?user=", "?user=%20"}) {
                assertBadRequest(client, server.port(), query, "User ID must not be blank");
            }
            for (String limit : new String[]{"0", "-1"}) {
                assertBadRequest(client, server.port(), "?user=maya&limit=" + limit, "Limit must be at least 1");
            }
            for (String limit : new String[]{"", "three", "2147483648"}) {
                assertBadRequest(client, server.port(), "?user=maya&limit=" + limit, "limit requires a positive integer");
            }
        }
        assertEscapedTitle();
        assertListenerHistoryExtremes();
    }

    private static void assertMetrics(HttpClient client, int port, int ok, int rejected, int tracks, int rows) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + "/metrics");
        var response = client.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
        assertNoStore(response);
        String expected = "# TYPE music_recommendation_requests_total counter\n"
                + "music_recommendation_requests_total{status=\"200\"} " + ok + "\n"
                + "music_recommendation_requests_total{status=\"400\"} " + rejected + "\n";
        if (response.statusCode() != 200 || !response.body().startsWith(expected)
                || !response.body().contains("# TYPE music_catalog_tracks gauge\nmusic_catalog_tracks " + tracks + "\n")
                || !response.body().contains("# TYPE music_listening_rows gauge\nmusic_listening_rows " + rows + "\n")
                || !response.body().lines().anyMatch(line -> line.equals("music_recommendation_duration_seconds_count " + (ok + rejected)))
                || !response.headers().firstValue("Content-Type").orElse("").startsWith("text/plain; version=0.0.4")) {
            throw new AssertionError("Unexpected metrics response: " + response + " " + response.body());
        }
    }

    private static void assertServiceEndpoints(HttpClient client, int port) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + "/ready");
        var body = HttpResponse.BodyHandlers.ofString();
        var ready = client.send(HttpRequest.newBuilder(uri).build(), body);
        assertNoStore(ready);
        if (ready.statusCode() != 200 || !ready.body().equals("{\"status\":\"ready\"}")
                || !ready.headers().firstValue("Content-Type").orElse("").startsWith("application/json")) {
            throw new AssertionError("Unexpected readiness response: " + ready + " " + ready.body());
        }
        var head = client.send(HttpRequest.newBuilder(uri).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), body);
        assertNoStore(head);
        if (head.statusCode() != 200 || !head.body().isEmpty()
                || !head.headers().firstValue("Content-Type").equals(ready.headers().firstValue("Content-Type"))
                || !head.headers().firstValue("Content-Length").equals(ready.headers().firstValue("Content-Length"))) {
            throw new AssertionError("Unexpected HEAD readiness response: " + head);
        }
        var version = client.send(HttpRequest.newBuilder(uri.resolve("/version")).build(), body);
        if (version.statusCode() != 200 || !version.body().equals("{\"revision\":\"unknown\"}")
                || !version.headers().firstValue("Content-Type").orElse("").startsWith("application/json")) {
            throw new AssertionError("Unexpected classpath version response: " + version + " " + version.body());
        }
        for (String path : List.of("/ready", "/version", "/metrics", "/recommendations")) {
            var request = HttpRequest.newBuilder(uri.resolve(path)).POST(HttpRequest.BodyPublishers.noBody()).build();
            var post = client.send(request, body);
            String allowed = path.equals("/ready") ? "GET, HEAD" : "GET";
            if (post.statusCode() != 405 || !post.headers().firstValue("Allow").orElse("").equals(allowed)) {
                throw new AssertionError("Unexpected method response for " + path + ": " + post);
            }
        }
        for (String path : List.of("/", "/missing", "/ready/extra", "/version/extra", "/metrics/extra", "/recommendations/extra")) {
            var response = client.send(HttpRequest.newBuilder(uri.resolve(path)).build(), body);
            if (response.statusCode() != 404 || !response.body().equals("{\"error\":\"Unknown path\"}")
                    || !response.headers().firstValue("Content-Type").orElse("").equals("application/json; charset=utf-8")) {
                throw new AssertionError("Unexpected response for " + path + ": " + response + " " + response.body());
            }
        }
    }

    private static void assertListenerHistoryExtremes() throws Exception {
        var first = new Track("a", "First", "Artist", "Jazz");
        var favorite = new Track("z", "Favorite", "Artist", "Jazz");
        var history = List.of(new Listening("regular listener", "a", 1), new Listening("regular listener", "z", 9));
        var model = new Recommender(new MusicData(List.of(first, favorite), history));
        try (var server = RecommendationServer.start(model, 0, 1, Map.of("hidden", Set.of("a", "z")))) {
            var client = HttpClient.newHttpClient();
            var newcomer = request(client, server.port(), "?user=new").get(10, TimeUnit.SECONDS);
            assertRanking(newcomer, List.of(new Recommender.Recommendation(
                    favorite, 1.0, "Popular across listening history")));

            var hidden = request(client, server.port(), "?user=hidden").get(10, TimeUnit.SECONDS);
            assertRanking(hidden, List.of());
            var regular = request(client, server.port(), "?user=regular%20listener").get(10, TimeUnit.SECONDS);
            assertRanking(regular, List.of());
        }
    }

    private static void assertEscapedTitle() throws Exception {
        var track = new Track("t1", "Café \"Live\" \\ Encore", "Artist", "Jazz");
        var model = new Recommender(new MusicData(List.of(track), List.of()));
        try (var server = RecommendationServer.start(model, 0, 1)) {
            var response = request(HttpClient.newHttpClient(), server.port(), "?user=new")
                    .get(10, TimeUnit.SECONDS);
            assertMetrics(HttpClient.newHttpClient(), server.port(), 1, 0, 1, 0);
            String expectedTitle = "\"title\":\"Café \\\"Live\\\" \\\\ Encore\"";
            if (response.statusCode() != 200 || !response.body().contains(expectedTitle)) {
                throw new AssertionError("Unexpected JSON title in " + response.body());
            }
        }
    }

    private static CompletableFuture<HttpResponse<String>> request(HttpClient client, int port, String query) {
        var uri = URI.create("http://127.0.0.1:" + port + "/recommendations" + query);
        return client.sendAsync(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertBadRequest(HttpClient client, int port, String query, String message) throws Exception {
        var response = request(client, port, query).get(10, TimeUnit.SECONDS);
        assertNoStore(response);
        String mediaType = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0];
        String expected = "{\"error\":\"" + message + "\"}";
        if (response.statusCode() != 400 || !mediaType.equalsIgnoreCase("application/json")
                || !expected.equals(response.body())) {
            throw new AssertionError("Unexpected error response for " + query + ": " + response + " " + response.body());
        }
    }

    private static void assertNoStore(HttpResponse<String> response) {
        if (!response.headers().allValues("Cache-Control").equals(List.of("no-store"))) {
            throw new AssertionError("Expected Cache-Control: no-store on " + response);
        }
    }

    private static void assertRanking(HttpResponse<String> response, List<Recommender.Recommendation> picks) {
        assertNoStore(response);
        var expected = new StringJoiner(",", "{\"recommendations\":[", "]}");
        for (var pick : picks) {
            var track = pick.track();
            expected.add("""
                    {"id":"%s","title":"%s","artist":"%s","genre":"%s","score":%s,"explanation":"%s"}"""
                    .formatted(track.id(), track.title(), track.artist(), track.genre(), pick.score(), pick.reason()));
        }
        if (response.statusCode() != 200 || !expected.toString().equals(response.body())) {
            throw new AssertionError("Expected " + expected + " but got " + response + " " + response.body());
        }
    }
}
