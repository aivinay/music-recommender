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
        private final Map<String, ListenerHistory> listeners = new TreeMap<>();

        Builder(Instant cutoff) {
            if (cutoff == null) throw new IllegalArgumentException("cutoff is required");
            this.cutoff = cutoff;
        }

        void add(PlayEvent event) {
            var listener = listeners.computeIfAbsent(event.userId(), id -> new ListenerHistory());
            var history = listener.tracks.computeIfAbsent(event.trackId(), id -> new TrackHistory());
            if (event.playedAt().isBefore(cutoff)) {
                if (history.trainingPlays == Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Training play count exceeds the supported maximum");
                }
                history.trainingPlays++;
                listener.trained = true;
                if (history.firstFuture != null) {
                    listener.futureOnlyPairs--;
                    history.firstFuture = null;
                }
            } else if (history.trainingPlays == 0) {
                if (history.firstFuture == null) {
                    listener.futureOnlyPairs++;
                    history.firstFuture = event.playedAt();
                } else if (event.playedAt().isBefore(history.firstFuture)) {
                    history.firstFuture = event.playedAt();
                }
            }
        }

        DiscoverySplit finishForScoring() {
            int missingTraining = 0;
            for (var listener : listeners.values()) {
                if (!listener.trained) missingTraining++;
                else if (listener.futureOnlyPairs > 0) return finish();
            }
            return new DiscoverySplit(List.of(), Map.of(), missingTraining, listeners.size() - missingTraining);
        }

        DiscoverySplit finish() {
            List<Listening> training = new ArrayList<>();
            Map<String, String> targets = new TreeMap<>();
            int missingTraining = 0;
            int missingDiscovery = 0;
            for (var listener : listeners.entrySet()) {
                if (!listener.getValue().trained) {
                    missingTraining++;
                    continue;
                }
                String target = null;
                Instant earliest = null;
                // Ascending track IDs break ties between discoveries at the same instant.
                for (var track : listener.getValue().tracks.entrySet()) {
                    TrackHistory history = track.getValue();
                    if (history.trainingPlays > 0) {
                        training.add(new Listening(listener.getKey(), track.getKey(), history.trainingPlays));
                    } else if (earliest == null || history.firstFuture.isBefore(earliest)) {
                        earliest = history.firstFuture;
                        target = track.getKey();
                    }
                }
                if (target == null) missingDiscovery++;
                else targets.put(listener.getKey(), target);
            }
            return new DiscoverySplit(List.copyOf(training), Collections.unmodifiableMap(targets),
                    missingTraining, missingDiscovery);
        }
    }

    private static final class ListenerHistory {
        final Map<String, TrackHistory> tracks = new TreeMap<>();
        boolean trained;
        int futureOnlyPairs;
    }

    private static final class TrackHistory {
        int trainingPlays;
        Instant firstFuture;
    }
}
