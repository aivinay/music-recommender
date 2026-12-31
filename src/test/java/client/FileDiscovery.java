package client;

import java.nio.file.Path;
import java.time.Instant;
import music.Evaluator;

class FileDiscovery {
    public static void main(String[] args) throws Exception {
        var report = Evaluator.evaluateDiscoveryFiles(Path.of(args[0]), Path.of(args[1]),
                Instant.parse(args[2]), 3);
        System.out.printf("%d %d %d%n", report.rankings().listeners(),
                report.missingTraining(), report.missingDiscovery());
    }
}
