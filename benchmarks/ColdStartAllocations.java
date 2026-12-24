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
// Append artist-cap to compare capped and uncapped personalized requests on one ten-artist catalog.
class ColdStartAllocations {
    public static void main(String[] args) {
        if (args.length > 1) throw new IllegalArgumentException("Expected at most one scenario");
        String scenario = args.length == 0 ? "newcomer" : args[0];
        int heard = switch (scenario) {
            case "newcomer" -> 0;
            case "personalized", "artist-cap" -> 1;
            case "heard-seed" -> 2_000;
            default -> throw new IllegalArgumentException("Unknown scenario: " + scenario);
        };
        String user = heard == 0 ? "new" : "known";
        var history = IntStream.range(0, heard).mapToObj(i -> new Listening(user, "t" + i, 2)).toList();
        List<String> seeds = scenario.equals("heard-seed") ? List.of("t0") : List.of();
        boolean compareArtistCap = scenario.equals("artist-cap");
        var tracks = IntStream.range(0, 10_000)
                .mapToObj(i -> new Track("t" + i, "Title " + i,
                        compareArtistCap ? "Artist " + (i % 10) : "Artist", "Genre"))
                .toList();
        var model = new Recommender(new MusicData(tracks, history));
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        if (meter == null || !meter.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("This benchmark requires thread allocation counters");
        }
        meter.setThreadAllocatedMemoryEnabled(true);
        if (compareArtistCap) {
            checkIds(model.recommend(user, 5), List.of("t10", "t100", "t1000", "t1010", "t1020"));
            checkIds(model.recommend(user, 5, 1), List.of("t10", "t1", "t1002", "t1003", "t1004"));
            measure(model, meter, user, seeds, Integer.MAX_VALUE, "artist-cap (uncapped)");
            measure(model, meter, user, seeds, 1, "artist-cap (one per artist)");
        } else {
            measure(model, meter, user, seeds, Integer.MAX_VALUE, scenario);
        }
    }

    private static void checkIds(List<Recommender.Recommendation> picks, List<String> expected) {
        var ids = picks.stream().map(pick -> pick.track().id()).toList();
        if (!ids.equals(expected)) throw new AssertionError("Expected " + expected + ", got " + ids);
    }

    private static void measure(Recommender model, ThreadMXBean meter, String user, List<String> seeds,
                                int maxPerArtist, String scenario) {
        for (int i = 0; i < 20; i++) model.recommend(user, 5, maxPerArtist, Set.of(), seeds);

        int queries = 50;
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < queries; i++) {
            if (model.recommend(user, 5, maxPerArtist, Set.of(), seeds).size() != 5) throw new AssertionError("Expected five tracks");
        }
        long allocated = meter.getCurrentThreadAllocatedBytes() - start;
        System.out.println(allocated / queries + " bytes per five-track " + scenario + " query");
    }
}
