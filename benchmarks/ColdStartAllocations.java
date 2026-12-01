import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import music.Listening;
import music.MusicData;
import music.Recommender;
import music.Track;

// After make build, run: java -cp build/music-recommender.jar benchmarks/ColdStartAllocations.java
// Append personalized to measure the same catalog for a listener with one previously played track.
// Append heard-seed to measure a 2,000-track history with t0 supplied as a favorite.
class ColdStartAllocations {
    public static void main(String[] args) {
        if (args.length > 1) throw new IllegalArgumentException("Expected at most one scenario");
        String scenario = args.length == 0 ? "newcomer" : args[0];
        int heard = switch (scenario) {
            case "newcomer" -> 0;
            case "personalized" -> 1;
            case "heard-seed" -> 2_000;
            default -> throw new IllegalArgumentException("Unknown scenario: " + scenario);
        };
        String user = heard == 0 ? "new" : "known";
        var history = IntStream.range(0, heard).mapToObj(i -> new Listening(user, "t" + i, 2)).toList();
        List<String> seeds = scenario.equals("heard-seed") ? List.of("t0") : List.of();
        var tracks = IntStream.range(0, 10_000)
                .mapToObj(i -> new Track("t" + i, "Title " + i, "Artist", "Genre"))
                .toList();
        var model = new Recommender(new MusicData(tracks, history));
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        if (meter == null || !meter.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("This benchmark requires thread allocation counters");
        }
        meter.setThreadAllocatedMemoryEnabled(true);
        for (int i = 0; i < 20; i++) model.recommend(user, 5, Integer.MAX_VALUE, Set.of(), seeds);

        int queries = 50;
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < queries; i++) {
            if (model.recommend(user, 5, Integer.MAX_VALUE, Set.of(), seeds).size() != 5) throw new AssertionError("Expected five tracks");
        }
        long allocated = meter.getCurrentThreadAllocatedBytes() - start;
        System.out.println(allocated / queries + " bytes per five-track " + scenario + " query");
    }
}
