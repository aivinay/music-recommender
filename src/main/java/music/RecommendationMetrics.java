package music;

final class RecommendationMetrics {
    private static final String DURATION = "music_recommendation_duration_seconds";
    private static final int[] BOUNDS_MS = {1, 5, 10, 25, 50, 100, 250, 500, 1000};
    private final long[] buckets = new long[BOUNDS_MS.length];
    private final long startTimeSeconds;
    private final int defaultLimit;
    private final int defaultMaxPerArtist;
    private long callerRuns;
    private long successful;
    private long rejected;
    private long emptyResults;
    private long returnedTracks;
    private double totalSeconds;

    RecommendationMetrics(long startTimeSeconds, int defaultLimit, int defaultMaxPerArtist) {
        this.defaultLimit = defaultLimit;
        this.defaultMaxPerArtist = defaultMaxPerArtist;
        this.startTimeSeconds = startTimeSeconds;
    }

    synchronized void recordCallerRun() {
        callerRuns++;
    }

    synchronized void record(int status, int pickCount, long elapsedNanos) {
        if (status == 200) {
            successful++;
            returnedTracks += pickCount;
            if (pickCount == 0) emptyResults++;
        } else {
            rejected++;
        }
        totalSeconds += elapsedNanos / 1_000_000_000.0;
        for (int i = 0; i < BOUNDS_MS.length; i++) {
            if (elapsedNanos <= BOUNDS_MS[i] * 1_000_000L) buckets[i]++;
        }
    }

    synchronized String render(Recommender model, long exclusions, long feedbackListeners, int queueDepth, int activeWorkers) {
        var output = new StringBuilder();
        output.append("# HELP music_recommendation_requests_total Successful recommendations and query validation failures. ")
                .append("Excludes probes and routing errors.\n")
                .append("# TYPE music_recommendation_requests_total counter\n")
                .append("music_recommendation_requests_total{status=\"200\"} ").append(successful).append('\n')
                .append("music_recommendation_requests_total{status=\"400\"} ").append(rejected).append('\n')
                .append("# TYPE music_recommendation_empty_results_total counter\n")
                .append("music_recommendation_empty_results_total ").append(emptyResults).append('\n')
                .append("# HELP music_recommendation_tracks_total Tracks in successful recommendation responses.\n")
                .append("# TYPE music_recommendation_tracks_total counter\n")
                .append("music_recommendation_tracks_total ").append(returnedTracks).append('\n')
                .append("# HELP ").append(DURATION)
                .append(" Seconds from recommendation handler entry through response preparation ")
                .append("for successful and rejected requests, excluding the network write.\n")
                .append("# TYPE ").append(DURATION).append(" histogram\n");
        for (int i = 0; i < BOUNDS_MS.length; i++) {
            output.append(DURATION).append("_bucket{le=\"").append(BOUNDS_MS[i] / 1000.0)
                    .append("\"} ").append(buckets[i]).append('\n');
        }
        long count = successful + rejected;
        return output.append(DURATION).append("_bucket{le=\"+Inf\"} ").append(count).append('\n')
                .append(DURATION).append("_count ").append(count).append('\n')
                .append(DURATION).append("_sum ").append(totalSeconds).append('\n')
                .append("# HELP music_server_start_time_seconds Unix timestamp in seconds when this server instance started.\n")
                .append("# TYPE music_server_start_time_seconds gauge\n")
                .append("music_server_start_time_seconds ").append(startTimeSeconds).append('\n')
                .append("# HELP music_recommendation_default_limit Maximum tracks returned when a request omits limit.\n")
                .append("# TYPE music_recommendation_default_limit gauge\n")
                .append("music_recommendation_default_limit ").append(defaultLimit).append('\n')
                .append("# HELP music_recommendation_default_max_per_artist Startup artist cap, or zero when omitted.\n")
                .append("# TYPE music_recommendation_default_max_per_artist gauge\n")
                .append("music_recommendation_default_max_per_artist ").append(defaultMaxPerArtist).append('\n')
                .append("# HELP music_http_caller_runs_total HTTP tasks run by the submitting thread when the worker queue is full.\n")
                .append("# TYPE music_http_caller_runs_total counter\n")
                .append("music_http_caller_runs_total ").append(callerRuns).append('\n')
                .append("# HELP music_http_active_workers Approximate number of HTTP pool threads executing tasks.\n")
                .append("# TYPE music_http_active_workers gauge\n")
                .append("music_http_active_workers ").append(activeWorkers).append('\n')
                .append("# HELP music_http_queue_depth HTTP tasks waiting for a worker.\n")
                .append("# TYPE music_http_queue_depth gauge\n")
                .append("music_http_queue_depth ").append(queueDepth).append('\n')
                .append("# HELP music_catalog_tracks Tracks in the loaded catalog.\n")
                .append("# TYPE music_catalog_tracks gauge\n")
                .append("music_catalog_tracks ").append(model.trackCount()).append('\n')
                .append("# HELP music_catalog_tracks_with_history Distinct catalog tracks with listening history in the loaded snapshot.\n")
                .append("# TYPE music_catalog_tracks_with_history gauge\n")
                .append("music_catalog_tracks_with_history ").append(model.tracksWithHistory()).append('\n')
                .append("# HELP music_listening_rows Listener-track rows in the loaded aggregate listening history.\n")
                .append("# TYPE music_listening_rows gauge\n")
                .append("music_listening_rows ").append(model.listeningRowCount()).append('\n')
                .append("# HELP music_history_listeners Distinct listeners in the loaded aggregate listening history.\n")
                .append("# TYPE music_history_listeners gauge\n")
                .append("music_history_listeners ").append(model.listenerCount()).append('\n')
                .append("# HELP music_history_plays Sum of play counts in the loaded aggregate listening history.\n")
                .append("# TYPE music_history_plays gauge\n")
                .append("music_history_plays ").append(model.historyPlays()).append('\n')
                .append("# HELP music_feedback_exclusions Distinct listener-track pairs hidden by the loaded feedback.\n")
                .append("# TYPE music_feedback_exclusions gauge\n")
                .append("music_feedback_exclusions ").append(exclusions).append('\n')
                .append("# HELP music_feedback_listeners Listeners with at least one exclusion in the loaded feedback.\n")
                .append("# TYPE music_feedback_listeners gauge\n")
                .append("music_feedback_listeners ").append(feedbackListeners).append('\n').toString();
    }
}
