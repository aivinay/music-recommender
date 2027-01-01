package client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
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
        String wrongPin = "0".repeat(64);
        // A missing event file makes an attempt to open it before checking the catalog observable.
        Path missingEvents = file.resolveSibling("absent-events.tsv");
        expectMismatch(catalog, wrongPin, catalogPin,
                () -> Evaluator.evaluateDiscoveryFiles(catalog, missingEvents, cutoff, 2, 1, wrongPin, null));
        expectMismatch(file, wrongPin, eventPin,
                () -> Evaluator.evaluateDiscoveryFiles(catalog, file, cutoff, 2, 1, catalogPin, wrongPin));
        expectMalformed("expectedTracksSha256",
                () -> Evaluator.evaluateDiscoveryFiles(catalog, file, cutoff, 2, 1, "a".repeat(63), null));
        expectMalformed("expectedEventsSha256",
                () -> Evaluator.evaluateDiscoveryFiles(catalog, file, cutoff, 2, 1, null, "g".repeat(64)));

        Path missingCatalog = catalog.resolveSibling("absent-catalog.tsv");
        expectInvalidArgument("limit must be positive",
                () -> Evaluator.evaluateDiscoveryFiles(missingCatalog, missingEvents, cutoff, 0));
        expectInvalidArgument("maxPerArtist must be positive",
                () -> Evaluator.evaluateDiscoveryFiles(missingCatalog, missingEvents, cutoff, 2, -1));
        expectInvalidArgument("cutoff is required",
                () -> Evaluator.evaluateDiscoveryFiles(missingCatalog, missingEvents, null, 2, 1, catalogPin, eventPin));
        try {
            Evaluator.evaluateDiscoveryFiles(missingCatalog, missingEvents, cutoff, 2);
            throw new AssertionError("Expected the missing catalog to cause an I/O failure");
        } catch (NoSuchFileException ex) {
            if (!missingCatalog.toString().equals(ex.getFile())) {
                throw new AssertionError("Expected an I/O failure for the catalog", ex);
            }
        }

        checkAggregatePins(catalog, Path.of(args[1]), data, catalogPin);

        var empty = new MusicData(data.tracks(), List.of());
        for (int cap : new int[]{0, -1}) {
            expectInvalidCap(() -> Evaluator.evaluate(empty, 2, cap));
            expectInvalidCap(() -> Evaluator.evaluateDiscovery(data.tracks(), List.of(), cutoff, 2, cap));
        }
    }

    private static void checkAggregatePins(Path catalog, Path history, MusicData expected, String catalogPin)
            throws Exception {
        String historyPin = digest(history);
        for (String tracksHash : new String[]{null, catalogPin}) {
            for (String historyHash : new String[]{null, historyPin}) {
                if (!expected.equals(MusicData.load(catalog, history, tracksHash, historyHash))) {
                    throw new AssertionError("Aggregate data changed when verifying checksums");
                }
            }
        }
        Path missingHistory = history.resolveSibling("absent-history.tsv");
        Path missingCatalog = catalog.resolveSibling("absent-catalog.tsv");
        String wrongPin = "0".repeat(64);
        expectMismatch(catalog, wrongPin, catalogPin,
                () -> MusicData.load(catalog, missingHistory, wrongPin, historyPin));
        expectMismatch(history, wrongPin, historyPin,
                () -> MusicData.load(catalog, history, catalogPin, wrongPin));
        expectMalformed("expectedTracksSha256",
                () -> MusicData.load(missingCatalog, missingHistory, "1234", null));
        expectMalformed("expectedHistorySha256",
                () -> MusicData.load(missingCatalog, missingHistory, null, "g".repeat(64)));
    }

    @FunctionalInterface
    private interface Evaluation {
        void run() throws IOException;
    }

    private static void expectMismatch(Path path, String expected, String actual, Evaluation evaluation)
            throws IOException {
        try {
            evaluation.run();
        } catch (IOException ex) {
            String message = ex.getMessage();
            if (!message.contains(path.toString()) || !message.contains("expected SHA-256 " + expected)
                    || !message.contains("actual " + actual)) {
                throw new AssertionError("Incomplete checksum diagnostic", ex);
            }
            return;
        }
        throw new AssertionError("Accepted input with a mismatched checksum");
    }

    private static void expectMalformed(String argument, Evaluation evaluation) throws IOException {
        try {
            evaluation.run();
        } catch (IllegalArgumentException ex) {
            if (!ex.getMessage().contains(argument) || !ex.getMessage().contains("64 hexadecimal digits")) {
                throw new AssertionError("Incomplete checksum format diagnostic", ex);
            }
            return;
        }
        throw new AssertionError("Accepted a malformed checksum");
    }

    private static void expectInvalidArgument(String message, Evaluation evaluate) throws IOException {
        try {
            evaluate.run();
        } catch (IllegalArgumentException ex) {
            if (!message.equals(ex.getMessage())) {
                throw new AssertionError("Expected " + message, ex);
            }
            return;
        }
        throw new AssertionError("Expected " + message);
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
