package music;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class RecommendationMetricsTest {
    private static final Recommender EMPTY_MODEL = new Recommender(new MusicData(List.of(), List.of()));

    public static void main(String[] args) throws Exception {
        testDatasetGauges();
        testStartTime();
        testCallerRuns();
        var metrics = new RecommendationMetrics(1234, 5, 0);
        int[] bounds = {1, 5, 10, 25, 50, 100, 250, 500, 1000};
        long totalNanos = 0;
        for (int bound : bounds) {
            long nanos = bound * 1_000_000L;
            metrics.record(200, 1, nanos);
            metrics.record(400, 0, nanos + 1);
            totalNanos += 2 * nanos + 1;
        }
        var lines = metrics.render(EMPTY_MODEL, 0, 0, 0, 0).lines().toList();
        String name = "music_recommendation_duration_seconds";
        for (int i = 0; i < bounds.length; i++) {
            String bucket = name + "_bucket{le=\"" + bounds[i] / 1000.0 + "\"} " + (2 * i + 1);
            if (!lines.contains(bucket)) throw new AssertionError("Missing " + bucket);
        }
        int count = 2 * bounds.length;
        if (!lines.contains(name + "_bucket{le=\"+Inf\"} " + count) || !lines.contains(name + "_count " + count)) {
            throw new AssertionError("Incorrect total observation count");
        }
        String prefix = name + "_sum ";
        double sum = lines.stream().filter(line -> line.startsWith(prefix))
                .mapToDouble(line -> Double.parseDouble(line.substring(prefix.length()))).findFirst().orElseThrow();
        if (!(Math.abs(sum - totalNanos / 1e9) < 1e-12)) throw new AssertionError("Incorrect sum: " + sum);
    }

    private static void testDatasetGauges() throws Exception {
        var data = MusicData.load(Path.of("examples/tracks.tsv"), Path.of("examples/listens.tsv"));
        var lines = new RecommendationMetrics(0, 5, 0).render(new Recommender(data), 2, 1, 0, 0).lines().toList();
        assertGauge(lines, "music_catalog_tracks", 14,
                "Tracks in the loaded catalog.");
        assertGauge(lines, "music_listening_rows", 24,
                "Listener-track rows in the loaded aggregate listening history.");
        assertGauge(lines, "music_history_listeners", 6,
                "Distinct listeners in the loaded aggregate listening history.");
        assertGauge(lines, "music_feedback_exclusions", 2,
                "Distinct listener-track pairs hidden by the loaded feedback.");
    }

    private static void assertGauge(List<String> lines, String name, int value, String description) {
        var family = lines.stream().filter(line -> line.startsWith("# HELP " + name + " ")
                || line.startsWith("# TYPE " + name + " ") || line.startsWith(name + " ")
                || line.startsWith(name + "{")).toList();
        var expected = List.of("# HELP " + name + " " + description, "# TYPE " + name + " gauge", name + " " + value);
        if (!family.equals(expected)) throw new AssertionError("Unexpected metric family: " + family);
    }

    private static void testStartTime() {
        var first = new RecommendationMetrics(100, 5, 0);
        var later = new RecommendationMetrics(200, 5, 0);
        assertStartTime(first, 100);
        first.record(200, 1, 1000);
        assertStartTime(later, 200);
        assertStartTime(first, 100);
    }

    private static void assertStartTime(RecommendationMetrics metrics, long expected) {
        String name = "music_server_start_time_seconds";
        var lines = metrics.render(EMPTY_MODEL, 0, 0, 0, 0).lines().toList();
        var samples = lines.stream().filter(line -> line.startsWith(name)).toList();
        if (!samples.equals(List.of(name + " " + expected)) || !lines.contains("# TYPE " + name + " gauge")
                || lines.stream().noneMatch(line -> line.startsWith("# HELP " + name + " "))) {
            throw new AssertionError("Unexpected start time metric: " + samples);
        }
    }

    private static void testCallerRuns() throws Exception {
        var metrics = new RecommendationMetrics(1234, 5, 0);
        var pool = RecommendationServer.newWorkers(metrics);
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(2);
        try {
            for (int i = 0; i < 2; i++) {
                pool.execute(() -> {
                    started.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            if (!started.await(5, TimeUnit.SECONDS)) throw new AssertionError("Workers did not start");
            assertWorkers(metrics, pool, 0, 2);
            pool.execute(() -> {});
            assertWorkers(metrics, pool, 1, 2);
            for (int i = 1; i < 32; i++) pool.execute(() -> {});
            assertCallerRuns(metrics, 0);
            var runner = new AtomicReference<Thread>();
            pool.execute(() -> runner.set(Thread.currentThread()));
            if (runner.get() != Thread.currentThread()) throw new AssertionError("Expected submitting thread");
            assertCallerRuns(metrics, 1);
            pool.shutdown();
            pool.execute(() -> { throw new AssertionError("Task ran after shutdown"); });
            assertCallerRuns(metrics, 1);
            release.countDown();
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Queue did not drain");
            assertWorkers(metrics, pool, 0, 0);
        } finally {
            release.countDown();
            pool.shutdownNow();
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Workers did not stop");
        }
    }

    private static void assertWorkers(RecommendationMetrics metrics, ThreadPoolExecutor pool, int queued, int active) {
        var lines = metrics.render(EMPTY_MODEL, 0, 0, pool.getQueue().size(), pool.getActiveCount()).lines().toList();
        if (!lines.contains("music_http_queue_depth " + queued) || !lines.contains("music_http_active_workers " + active)) {
            throw new AssertionError("Expected " + queued + " queued tasks and " + active + " active workers");
        }
    }

    private static void assertCallerRuns(RecommendationMetrics metrics, int expected) {
        String sample = "music_http_caller_runs_total " + expected;
        if (metrics.render(EMPTY_MODEL, 0, 0, 0, 0).lines().noneMatch(sample::equals)) {
            throw new AssertionError("Expected " + sample);
        }
    }
}
