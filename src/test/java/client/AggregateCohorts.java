package client;

import java.nio.file.Path;
import music.Evaluator;
import music.MusicData;

class AggregateCohorts {
    public static void main(String[] args) throws Exception {
        var data = MusicData.load(Path.of(args[0]), Path.of(args[1]));
        printCounts(Evaluator.evaluateAggregate(data, 3));
        printCounts(Evaluator.evaluateAggregate(data, 3, 1));
    }

    private static void printCounts(Evaluator.AggregateReport report) {
        System.out.println(report.rankings().listeners() + " " + report.insufficientHistory());
    }
}
