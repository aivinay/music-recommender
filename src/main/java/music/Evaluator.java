package music;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/** Evaluates personalized and popularity rankings against held-out tracks. */
public final class Evaluator {
    private static final Report EMPTY_REPORT = new Report(0, 0, 0, 0, 0);

    private Evaluator() {}

    public record Report(int listeners, double hitRate, double meanReciprocalRank,
                         double popularityHitRate, double popularityMeanReciprocalRank) {}

    public record DiscoveryReport(Report rankings, int missingTraining, int missingDiscovery) {}

    /**
     * Scores discoveries using plays strictly before the cutoff for training.
     * @throws IllegalArgumentException if cutoff is null, even when the event list is empty
     */
    public static DiscoveryReport evaluateDiscovery(List<Track> tracks, List<MusicData.PlayEvent> events,
                                                    Instant cutoff, int limit) {
        return evaluateDiscovery(tracks, events, cutoff, limit, Integer.MAX_VALUE);
    }

    /** Limits tracks per artist in both chronological rankings before scoring. */
    public static DiscoveryReport evaluateDiscovery(List<Track> tracks, List<MusicData.PlayEvent> events,
                                                    Instant cutoff, int limit, int maxPerArtist) {
        requirePositiveLimits(limit, maxPerArtist);
        var builder = new DiscoverySplit.Builder(cutoff);
        Set<String> trackIds = MusicData.catalogIds(tracks);
        for (MusicData.PlayEvent event : events) {
            if (!trackIds.contains(event.trackId())) {
                throw new IllegalArgumentException("Unknown track ID '" + event.trackId() + "'");
            }
            builder.add(event);
        }
        return scoreDiscovery(tracks, builder.finishForScoring(), limit, maxPerArtist);
    }

    /** Reads the catalog and streams chronological events from TSV files. */
    public static DiscoveryReport evaluateDiscoveryFiles(Path catalog, Path events, Instant cutoff, int limit)
            throws IOException {
        return evaluateDiscoveryFiles(catalog, events, cutoff, limit, Integer.MAX_VALUE);
    }

    /** Applies the artist cap to both rankings while streaming the event TSV. */
    public static DiscoveryReport evaluateDiscoveryFiles(Path catalog, Path events, Instant cutoff, int limit,
                                                         int maxPerArtist) throws IOException {
        return evaluateDiscoveryFiles(catalog, events, cutoff, limit, maxPerArtist, null, null);
    }

    /** Verifies each non-null expected SHA-256 while reading the corresponding TSV. */
    public static DiscoveryReport evaluateDiscoveryFiles(Path catalog, Path events, Instant cutoff, int limit,
                                                         int maxPerArtist, String expectedTracksSha256,
                                                         String expectedEventsSha256) throws IOException {
        if (expectedTracksSha256 != null) {
            MusicData.parseSha256("expectedTracksSha256", expectedTracksSha256);
        }
        if (expectedEventsSha256 != null) {
            MusicData.parseSha256("expectedEventsSha256", expectedEventsSha256);
        }
        requirePositiveLimits(limit, maxPerArtist);
        var builder = new DiscoverySplit.Builder(cutoff);
        List<Track> tracks = new ArrayList<>();
        Set<String> trackIds = MusicData.readCatalog(catalog, expectedTracksSha256, tracks::add);
        return scoreDiscoveryFile(tracks, trackIds, events, builder, limit, maxPerArtist, expectedEventsSha256);
    }

    static DiscoveryReport evaluateDiscoveryFile(List<Track> tracks, Path events, Instant cutoff, int limit,
                                                  String expectedEventsSha256)
            throws IOException {
        return evaluateDiscoveryFile(tracks, events, cutoff, limit, Integer.MAX_VALUE, expectedEventsSha256);
    }

    static DiscoveryReport evaluateDiscoveryFile(List<Track> tracks, Path events, Instant cutoff, int limit,
                                                 int maxPerArtist, String expectedEventsSha256) throws IOException {
        requirePositiveLimits(limit, maxPerArtist);
        var builder = new DiscoverySplit.Builder(cutoff);
        return scoreDiscoveryFile(tracks, MusicData.catalogIds(tracks), events, builder, limit, maxPerArtist,
                expectedEventsSha256);
    }

    private static DiscoveryReport scoreDiscoveryFile(List<Track> tracks, Set<String> trackIds, Path events,
                                                       DiscoverySplit.Builder builder, int limit, int maxPerArtist,
                                                       String expectedEventsSha256)
            throws IOException {
        MusicData.forEachEvent(events, trackIds, builder::add, expectedEventsSha256);
        return scoreDiscovery(tracks, builder.finishForScoring(), limit, maxPerArtist);
    }

    private static DiscoveryReport scoreDiscovery(List<Track> tracks, DiscoverySplit split, int limit, int maxPerArtist) {
        if (split.targets().isEmpty()) {
            return new DiscoveryReport(EMPTY_REPORT, split.missingTraining(), split.missingDiscovery());
        }
        Report rankings = score(new MusicData(tracks, split.training()), split.targets(), limit, maxPerArtist);
        return new DiscoveryReport(rankings, split.missingTraining(), split.missingDiscovery());
    }

    public static Report evaluate(MusicData data, int limit) {
        return evaluate(data, limit, Integer.MAX_VALUE);
    }

    /** Limits tracks per artist in both aggregate rankings before scoring. */
    public static Report evaluate(MusicData data, int limit, int maxPerArtist) {
        return evaluateAggregate(data, limit, maxPerArtist).rankings();
    }

    /** Rankings for eligible listeners and the number with fewer than two distinct tracks. */
    public record AggregateReport(Report rankings, int insufficientHistory) {}

    private static void requirePositiveLimits(int limit, int maxPerArtist) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        if (maxPerArtist < 1) {
            throw new IllegalArgumentException("maxPerArtist must be positive");
        }
    }

    private static Report score(MusicData training, Map<String, String> heldOut, int limit, int maxPerArtist) {
        int listeners = heldOut.size();
        Map<String, Set<String>> heard = new HashMap<>();
        for (String user : heldOut.keySet()) heard.put(user, new HashSet<>());
        Map<String, Long> playCounts = new HashMap<>();
        for (Listening row : training.history()) {
            Set<String> excluded = heard.get(row.userId());
            if (excluded != null) excluded.add(row.trackId());
            playCounts.merge(row.trackId(), (long) row.plays(), Long::sum);
        }

        Recommender recommender = new Recommender(training);
        List<Track> popular = training.tracks().stream()
                .sorted(Comparator.<Track>comparingLong(track -> playCounts.getOrDefault(track.id(), 0L))
                        .reversed().thenComparing(Track::id))
                .toList();

        Tally personalized = new Tally();
        Tally baseline = new Tally();
        for (var entry : heldOut.entrySet()) {
            String user = entry.getKey();
            String target = entry.getValue();
            var picks = recommender.recommend(user, limit, maxPerArtist);
            for (int i = 0; i < picks.size(); i++) {
                if (target.equals(picks.get(i).track().id())) {
                    personalized.hit(i + 1);
                    break;
                }
            }
            Set<String> excluded = heard.get(user);
            int rank = 0;
            Map<String, Integer> artistCounts = maxPerArtist < limit ? new HashMap<>() : Map.of();
            for (Track track : popular) {
                String id = track.id();
                if (excluded.contains(id)) continue;
                if (maxPerArtist < limit) {
                    String artist = track.artist().toLowerCase(Locale.ROOT);
                    int count = artistCounts.getOrDefault(artist, 0);
                    if (count == maxPerArtist) continue;
                    artistCounts.put(artist, count + 1);
                }
                rank++;
                if (target.equals(id)) {
                    baseline.hit(rank);
                    break;
                }
                if (rank == limit) break;
            }
        }
        return new Report(listeners, (double) personalized.hits / listeners,
                personalized.reciprocalRanks / listeners, (double) baseline.hits / listeners,
                baseline.reciprocalRanks / listeners);
    }

    /** Scores aggregate history and reports the listeners omitted by the holdout split. */
    public static AggregateReport evaluateAggregate(MusicData data, int limit) {
        return evaluateAggregate(data, limit, Integer.MAX_VALUE);
    }

    /** Applies the per-artist limit to both rankings using the same holdout split. */
    public static AggregateReport evaluateAggregate(MusicData data, int limit, int maxPerArtist) {
        requirePositiveLimits(limit, maxPerArtist);
        Map<String, List<String>> byUser = new HashMap<>();
        for (Listening row : data.history()) {
            var tracks = byUser.get(row.userId());
            if (tracks == null) {
                byUser.put(row.userId(), List.of(row.trackId()));
            } else {
                if (tracks.size() == 1) {
                    var eligibleTracks = new ArrayList<String>();
                    eligibleTracks.add(tracks.get(0));
                    byUser.put(row.userId(), eligibleTracks);
                    tracks = eligibleTracks;
                }
                tracks.add(row.trackId());
            }
        }
        Map<String, String> heldOut = new TreeMap<>();
        for (var entry : byUser.entrySet()) {
            List<String> ids = entry.getValue();
            if (ids.size() >= 2) {
                ids.sort(Comparator.naturalOrder());
                String user = entry.getKey();
                int index = new Random(user.hashCode()).nextInt(ids.size());
                heldOut.put(user, ids.get(index));
            }
        }
        int insufficientHistory = byUser.size() - heldOut.size();
        if (heldOut.isEmpty()) {
            return new AggregateReport(EMPTY_REPORT, insufficientHistory);
        }
        List<Listening> training = data.history().stream()
                .filter(row -> !row.trackId().equals(heldOut.get(row.userId())))
                .toList();
        Report rankings = score(new MusicData(data.tracks(), training), heldOut, limit, maxPerArtist);
        return new AggregateReport(rankings, insufficientHistory);
    }

    private static final class Tally {
        int hits;
        double reciprocalRanks;

        void hit(int rank) {
            hits++;
            reciprocalRanks += 1.0 / rank;
        }
    }
}
