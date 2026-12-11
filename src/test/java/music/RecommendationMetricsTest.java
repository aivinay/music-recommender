package music;

public final class RecommendationMetricsTest {
    public static void main(String[] args) {
        var metrics = new RecommendationMetrics();
        int[] bounds = {1, 5, 10, 25, 50, 100, 250, 500, 1000};
        long totalNanos = 0;
        for (int bound : bounds) {
            long nanos = bound * 1_000_000L;
            metrics.record(200, 1, nanos);
            metrics.record(400, 0, nanos + 1);
            totalNanos += 2 * nanos + 1;
        }
        var lines = metrics.render(0, 0, 0, 0, 0).lines().toList();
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
}
