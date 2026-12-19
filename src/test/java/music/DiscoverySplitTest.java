package music;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import music.MusicData.PlayEvent;

public final class DiscoverySplitTest {
    public static void main(String[] args) throws Exception {
        checksRepeatOnlyScoring();
        checksDisjointListeners();
        var catalog = MusicData.load(Path.of("examples/tracks.tsv"), Path.of("examples/listens.tsv")).tracks();
        var events = new ArrayList<>(MusicData.loadEvents(Path.of("examples/chronological-plays.tsv"), catalog));
        var cutoff = Instant.parse("2026-01-01T00:00:00Z");
        events.add(new PlayEvent("maya", "t01", cutoff.minusSeconds(1)));
        events.add(new PlayEvent("maya", "t02", cutoff.plusSeconds(1)));
        var expected = new DiscoverySplit(List.of(new Listening("lee", "t04", 1),
                new Listening("maya", "t01", 2)), Map.of("maya", "t03"), 1, 1);
        check(expected, DiscoverySplit.from(events, cutoff));
        var trainingOnly = new DiscoverySplit.Builder(Instant.MAX);
        events.forEach(trainingOnly::add);
        check(new DiscoverySplit(List.of(), Map.of(), 0, 3), trainingOnly.finishForScoring());
        if (trainingOnly.finish().training().isEmpty()) throw new AssertionError("Full split lost training");
        var emptyRankings = new Evaluator.DiscoveryReport(new Evaluator.Report(0, 0, 0, 0, 0), 0, 3);
        checkReport(emptyRankings, Evaluator.evaluateDiscovery(catalog, events, Instant.MAX, 3));
        checkReport(emptyRankings, Evaluator.evaluateDiscoveryFile(catalog,
                Path.of("examples/chronological-plays.tsv"), Instant.MAX, 3, null));
        // Maya's target t03 ties for first on artist and genre, winning by ID.
        // Popularity ranks t04 first, then the unplayed t02 and t03 by ID.
        var expectedReport = new Evaluator.DiscoveryReport(
                new Evaluator.Report(1, 1, 1, 1, 1.0 / 3), 1, 1);
        checkReport(expectedReport, Evaluator.evaluateDiscovery(catalog, events, cutoff, 3));
        Collections.reverse(events);
        check(expected, DiscoverySplit.from(events, cutoff));

        events.add(new PlayEvent("newcomer", "t03", cutoff.plusSeconds(2)));
        check(expected, DiscoverySplit.from(events, cutoff));
        // These future plays would give a neighbor a shared track and inflate t14's popularity.
        events.add(new PlayEvent("newcomer", "t01", cutoff.plusSeconds(3)));
        for (int i = 0; i < 10; i++) {
            events.add(new PlayEvent("newcomer", "t14", cutoff.plusSeconds(4 + i)));
        }
        checkReport(expectedReport, Evaluator.evaluateDiscovery(catalog, events, cutoff, 3));
        checkReport(new Evaluator.DiscoveryReport(new Evaluator.Report(0, 0, 0, 0, 0), 3, 0),
                Evaluator.evaluateDiscovery(catalog, events, Instant.MIN, 3));
        check(new DiscoverySplit(List.of(), Map.of(), 3, 0), DiscoverySplit.from(events, Instant.MIN));
    }

    private static void checksDisjointListeners() {
        var builder = new DiscoverySplit.Builder(Instant.EPOCH);
        var before = Instant.EPOCH.minusSeconds(1);
        builder.add(new PlayEvent("lee", "a", before));
        builder.add(new PlayEvent("lee", "a", Instant.EPOCH));
        builder.add(new PlayEvent("maya", "b", Instant.EPOCH));
        check(new DiscoverySplit(List.of(), Map.of(), 1, 1), builder.finishForScoring());
        check(new DiscoverySplit(List.of(new Listening("lee", "a", 1)), Map.of(), 1, 1), builder.finish());

        builder.add(new PlayEvent("maya", "a", before));
        var rows = List.of(new Listening("lee", "a", 1), new Listening("maya", "a", 1));
        check(new DiscoverySplit(rows, Map.of("maya", "b"), 0, 1), builder.finishForScoring());
    }

    private static void checksRepeatOnlyScoring() {
        var earlier = new PlayEvent("maya", "a", Instant.EPOCH.minusSeconds(1));
        var repeat = new PlayEvent("maya", "a", Instant.EPOCH);
        var later = new PlayEvent("maya", "a", Instant.EPOCH.plusSeconds(1));
        var other = new PlayEvent("lee", "b", Instant.EPOCH.minusSeconds(1));
        var rows = List.of(new Listening("lee", "b", 1), new Listening("maya", "a", 1));
        for (var events : List.of(List.of(earlier, repeat, later), List.of(later, repeat, earlier))) {
            var builder = new DiscoverySplit.Builder(Instant.EPOCH);
            builder.add(other);
            events.forEach(builder::add);
            check(new DiscoverySplit(List.of(), Map.of(), 0, 2), builder.finishForScoring());
            check(new DiscoverySplit(rows, Map.of(), 0, 2), builder.finish());
            builder.add(new PlayEvent("maya", "b", Instant.EPOCH));
            check(new DiscoverySplit(rows, Map.of("maya", "b"), 0, 1), builder.finishForScoring());
        }
    }

    private static void checkReport(Evaluator.DiscoveryReport expected, Evaluator.DiscoveryReport actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void check(DiscoverySplit expected, DiscoverySplit actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }
}
