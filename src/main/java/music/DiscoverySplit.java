package music;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import music.MusicData.PlayEvent;

/** Training plays and next-discovery targets at a single global cutoff. */
record DiscoverySplit(List<Listening> training, Map<String, String> targets,
                      int missingTraining, int missingDiscovery) {
    static DiscoverySplit from(List<PlayEvent> events, Instant cutoff) {
        var builder = new Builder(cutoff);
        events.forEach(builder::add);
        return builder.finish();
    }

    static final class Builder {
        private final Instant cutoff;
        // Listener-track pairs seen at or after the cutoff with no known earlier play.
        private long futureOnlyPairs;
        private final Map<String, Map<String, TrackHistory>> listeners = new TreeMap<>();

        Builder(Instant cutoff) {
            if (cutoff == null) throw new IllegalArgumentException("cutoff is required");
            this.cutoff = cutoff;
        }

        void add(PlayEvent event) {
            var history = listeners.computeIfAbsent(event.userId(), id -> new TreeMap<>())
                    .computeIfAbsent(event.trackId(), id -> new TrackHistory());
            if (event.playedAt().isBefore(cutoff)) {
                if (history.trainingPlays == Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Training play count exceeds the supported maximum");
                }
                history.trainingPlays++;
                if (history.firstFuture != null) {
                    futureOnlyPairs--;
                    history.firstFuture = null;
                }
            } else if (history.trainingPlays == 0) {
                if (history.firstFuture == null) {
                    futureOnlyPairs++;
                    history.firstFuture = event.playedAt();
                } else if (event.playedAt().isBefore(history.firstFuture)) {
                    history.firstFuture = event.playedAt();
                }
            }
        }

        DiscoverySplit finishForScoring() {
            if (futureOnlyPairs == 0) {
                return new DiscoverySplit(List.of(), Map.of(), 0, listeners.size());
            }
            return finish();
        }

        DiscoverySplit finish() {
            List<Listening> training = new ArrayList<>();
            Map<String, String> targets = new TreeMap<>();
            int missingTraining = 0;
            int missingDiscovery = 0;
            for (var listener : listeners.entrySet()) {
                boolean trained = false;
                String target = null;
                Instant earliest = null;
                // Ascending track IDs break ties between discoveries at the same instant.
                for (var track : listener.getValue().entrySet()) {
                    TrackHistory history = track.getValue();
                    if (history.trainingPlays > 0) {
                        trained = true;
                        training.add(new Listening(listener.getKey(), track.getKey(), history.trainingPlays));
                    } else if (earliest == null || history.firstFuture.isBefore(earliest)) {
                        earliest = history.firstFuture;
                        target = track.getKey();
                    }
                }
                if (!trained) missingTraining++;
                else if (target == null) missingDiscovery++;
                else targets.put(listener.getKey(), target);
            }
            return new DiscoverySplit(List.copyOf(training), Collections.unmodifiableMap(targets),
                    missingTraining, missingDiscovery);
        }
    }

    private static final class TrackHistory {
        int trainingPlays;
        Instant firstFuture;
    }
}
