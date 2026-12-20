package music;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class EvaluatorTest {
    public static void main(String[] args) throws IOException {
        List<Track> tracks = List.of(
                new Track("a", "A", "Another Artist", "folk"),
                new Track("b", "B", "Another Artist", "folk"),
                new Track("y", "Y", "Shared Artist", "jazz"),
                new Track("z", "Z", "Shared Artist", "jazz"));
        rejectsMissingCutoff(tracks);
        rejectsUnknownEventTracks(tracks);
        checksCatalogWithoutTargets(tracks);
        rejectsDuplicateCatalogBeforeReadingEvents(tracks.get(0));
        countsTrainingOnlyListenersInRankings();
        List<Listening> history = List.of(new Listening("maya", "y", 7),
                new Listening("maya", "z", 9), new Listening("theo", "a", 1));
        MusicData data = new MusicData(tracks, history);

        // Either held-out jazz song matches Maya's training track. Only A has
        // remaining plays among unseen songs, and B wins the zero-play tie.
        check(new Evaluator.Report(1, 1, 1, 0, 0), Evaluator.evaluate(data, 1));
        check(new Evaluator.Report(1, 1, 1, 1, 1.0 / 3), Evaluator.evaluate(data, 3));

        // The heard jazz track precedes the target in popularity order but takes no rank.
        check(new Evaluator.Report(1, 1, 1, 0, 0), Evaluator.evaluate(data, 2));
        check(Evaluator.evaluate(data, 3), Evaluator.evaluate(data, 100));

        var reversed = new ArrayList<>(history);
        Collections.reverse(reversed);
        check(Evaluator.evaluate(data, 3), Evaluator.evaluate(new MusicData(tracks, reversed), 3));

        MusicData singles = new MusicData(tracks, List.of(new Listening("maya", "z", 7),
                new Listening("theo", "z", 1)));
        var skipped = Evaluator.evaluateAggregate(singles, 3);
        check(new Evaluator.Report(0, 0, 0, 0, 0), skipped.rankings());
        if (skipped.insufficientHistory() != 2) throw new AssertionError("Expected two skipped listeners");

        var interleaved = List.of(new Listening("maya", "z", 9), new Listening("theo", "a", 1),
                new Listening("maya", "y", 7));
        var mixed = Evaluator.evaluateAggregate(new MusicData(tracks, interleaved), 3);
        check(new Evaluator.Report(1, 1, 1, 1, 1.0 / 3), mixed.rankings());
        if (mixed.insufficientHistory() != 1) throw new AssertionError("Expected one skipped listener");
        try {
            Evaluator.evaluate(data, 0);
            throw new AssertionError("Expected a positive-limit check");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void countsTrainingOnlyListenersInRankings() {
        var tracks = List.of(new Track("a", "A", "X", "Jazz"),
                new Track("b", "B", "Y", "Rock"), new Track("c", "C", "Y", "Rock"));
        Instant cutoff = Instant.EPOCH;
        var events = new ArrayList<>(List.of(new MusicData.PlayEvent("me", "a", cutoff.minusSeconds(1)),
                new MusicData.PlayEvent("me", "c", cutoff)));
        check(new Evaluator.Report(1, 1, 0.5, 1, 0.5),
                Evaluator.evaluateDiscovery(tracks, events, cutoff, 2).rankings());
        events.add(new MusicData.PlayEvent("training-only", "c", cutoff.minusSeconds(1)));
        check(new Evaluator.Report(1, 1, 1, 1, 1),
                Evaluator.evaluateDiscovery(tracks, events, cutoff, 2).rankings());
    }

    private static void rejectsMissingCutoff(List<Track> tracks) throws IOException {
        var event = new MusicData.PlayEvent("maya", "a", Instant.EPOCH);
        for (var events : List.of(List.<MusicData.PlayEvent>of(), List.of(event))) {
            try {
                Evaluator.evaluateDiscovery(tracks, events, null, 1);
                throw new AssertionError("Accepted a missing cutoff");
            } catch (IllegalArgumentException expected) {
                if (!"cutoff is required".equals(expected.getMessage())) throw new AssertionError(expected);
            }
        }
        try {
            Evaluator.evaluateDiscoveryFile(tracks, Path.of("missing-events.tsv"), null, 1, null);
            throw new AssertionError("Accepted a missing cutoff for file evaluation");
        } catch (IllegalArgumentException expected) {
            if (!"cutoff is required".equals(expected.getMessage())) throw new AssertionError(expected);
        }
        var empty = Evaluator.evaluateDiscovery(tracks, List.of(), Instant.EPOCH, 1);
        check(new Evaluator.Report(0, 0, 0, 0, 0), empty.rankings());
    }

    private static void checksCatalogWithoutTargets(List<Track> tracks) throws IOException {
        var duplicate = List.of(tracks.get(0), tracks.get(0));
        var file = Files.createTempFile("events", ".tsv");
        try {
            Files.writeString(file, "user_id\ttrack_id\tplayed_at\n");
            for (boolean fromFile : List.of(false, true)) {
                try {
                    if (fromFile) Evaluator.evaluateDiscoveryFile(duplicate, file, Instant.EPOCH, 1, null);
                    else Evaluator.evaluateDiscovery(duplicate, List.of(), Instant.EPOCH, 1);
                    throw new AssertionError("Accepted duplicate catalog IDs with no targets");
                } catch (IllegalArgumentException expected) {
                    if (!"Duplicate track ID 'a'".equals(expected.getMessage())) throw new AssertionError(expected);
                }
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void rejectsDuplicateCatalogBeforeReadingEvents(Track track) {
        var unreadEvents = new AbstractList<MusicData.PlayEvent>() {
            @Override
            public int size() { return 1; }

            @Override
            public MusicData.PlayEvent get(int index) {
                throw new AssertionError("Read an event before rejecting the duplicate catalog ID");
            }
        };
        try {
            Evaluator.evaluateDiscovery(List.of(track, track), unreadEvents, Instant.EPOCH, 1);
            throw new AssertionError("Accepted duplicate catalog IDs");
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().equals("Duplicate track ID '" + track.id() + "'")) {
                throw new AssertionError(expected);
            }
        }
    }

    private static void rejectsUnknownEventTracks(List<Track> tracks) {
        Instant cutoff = Instant.EPOCH;
        var training = new MusicData.PlayEvent("maya", "a", cutoff.minusSeconds(2));
        var unknownTraining = new MusicData.PlayEvent("maya", "missing", cutoff.minusSeconds(1));
        var unknownFuture = new MusicData.PlayEvent("maya", "missing", cutoff.plusSeconds(1));
        var validTarget = new MusicData.PlayEvent("maya", "b", cutoff);
        for (var events : List.of(List.of(unknownTraining), List.of(training, unknownFuture),
                List.of(unknownFuture), List.of(training, validTarget, unknownFuture))) {
            try {
                Evaluator.evaluateDiscovery(tracks, events, cutoff, 1);
                throw new AssertionError("Accepted an event for a track outside the catalog");
            } catch (IllegalArgumentException expected) {
                if (!expected.getMessage().contains("missing")) throw new AssertionError(expected);
            }
        }
    }

    private static void check(Evaluator.Report expected, Evaluator.Report actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }
}
