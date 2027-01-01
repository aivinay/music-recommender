package client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.time.Instant;
import java.util.List;
import music.Evaluator;
import music.MusicData;

class CappedEvaluation {
    public static void main(String[] args) throws Exception {
        var data = MusicData.load(Path.of(args[0]), Path.of(args[1]));
        var events = MusicData.loadEvents(Path.of(args[2]), data.tracks());
        var cutoff = Instant.parse(args[3]);
        var capped = new Evaluator.Report(1, 1, 0.5, 1, 0.5);
        var uncapped = new Evaluator.Report(1, 0, 0, 0, 0);
        if (!capped.equals(Evaluator.evaluate(data, 2, 1))
                || !capped.equals(Evaluator.evaluateDiscovery(data.tracks(), events, cutoff, 2, 1).rankings())
                || !uncapped.equals(Evaluator.evaluate(data, 2))
                || !uncapped.equals(Evaluator.evaluateDiscovery(data.tracks(), events, cutoff, 2).rankings())) {
            throw new AssertionError("Unexpected repeated-artist fixture ranking");
        }
        var catalog = Path.of(args[0]);
        var file = Path.of(args[2]);
        if (!Evaluator.evaluateDiscoveryFiles(catalog, file, cutoff, 2, 1)
                .equals(Evaluator.evaluateDiscovery(data.tracks(), events, cutoff, 2, 1))
                || !Evaluator.evaluateDiscoveryFiles(catalog, file, cutoff, 2)
                .equals(Evaluator.evaluateDiscovery(data.tracks(), events, cutoff, 2))) {
            throw new AssertionError("File-backed and in-memory reports differ");
        }
        var expected = Evaluator.evaluateDiscoveryFiles(catalog, file, cutoff, 2, 1);
        String catalogPin = digest(catalog);
        String eventPin = digest(file);
        for (String tracksHash : new String[]{null, catalogPin}) {
            for (String eventsHash : new String[]{null, eventPin}) {
                var pinned = Evaluator.evaluateDiscoveryFiles(catalog, file, cutoff, 2, 1, tracksHash, eventsHash);
                if (!expected.equals(pinned)) {
                    throw new AssertionError("Checksum verification changed the discovery report");
                }
            }
        }
        var empty = new MusicData(data.tracks(), List.of());
        for (int cap : new int[]{0, -1}) {
            expectInvalidCap(() -> Evaluator.evaluate(empty, 2, cap));
            expectInvalidCap(() -> Evaluator.evaluateDiscovery(data.tracks(), List.of(), cutoff, 2, cap));
        }
    }

    private static String digest(Path fixture) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(fixture)));
    }

    private static void expectInvalidCap(Runnable evaluate) {
        try {
            evaluate.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Accepted a nonpositive artist cap");
    }
}
