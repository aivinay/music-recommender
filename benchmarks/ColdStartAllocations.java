import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.stream.IntStream;
import music.Listening;
import music.MusicData;
import music.Recommender;
import music.Track;

// After make build, run: java -cp build/music-recommender.jar benchmarks/ColdStartAllocations.java
// Append personalized to measure the same catalog for a listener with one previously played track.
class ColdStartAllocations {
    public static void main(String[] args) {
        if (args.length > 1 || (args.length == 1 && !args[0].equals("personalized"))) {
            throw new IllegalArgumentException("Expected no argument or personalized");
        }
        boolean personalized = args.length == 1;
        String user = personalized ? "known" : "new";
        List<Listening> history = personalized ? List.of(new Listening(user, "t0", 2)) : List.of();
        var tracks = IntStream.range(0, 10_000)
                .mapToObj(i -> new Track("t" + i, "Title " + i, "Artist", "Genre"))
                .toList();
        var model = new Recommender(new MusicData(tracks, history));
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        if (meter == null || !meter.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("This benchmark requires thread allocation counters");
        }
        meter.setThreadAllocatedMemoryEnabled(true);
        for (int i = 0; i < 20; i++) model.recommend(user, 5);

        int queries = 50;
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < queries; i++) {
            if (model.recommend(user, 5).size() != 5) throw new AssertionError("Expected five tracks");
        }
        long allocated = meter.getCurrentThreadAllocatedBytes() - start;
        String scenario = personalized ? "personalized" : "newcomer";
        System.out.println(allocated / queries + " bytes per five-track " + scenario + " query");
    }
}
