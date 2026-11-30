import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import music.Listening;
import music.MusicData;
import music.Recommender;
import music.Track;

// After make build: java -cp build/music-recommender.jar benchmarks/SparsePeerRanking.java
// Measures complete top-five queries from a one-track listener against 20 dense peers.
class SparsePeerRanking {
    public static void main(String[] args) {
        var tracks = new ArrayList<Track>();
        var history = new ArrayList<Listening>();
        for (int i = 0; i < 2_000; i++) {
            String id = "t" + i;
            tracks.add(new Track(id, id, "Artist", "Genre"));
            for (int peer = 0; peer < 20; peer++) {
                history.add(new Listening("peer" + peer, id, 1));
            }
        }
        history.add(new Listening("known", "t0", 1));
        var model = new Recommender(new MusicData(tracks, history));
        for (int i = 0; i < 20; i++) model.recommend("known", 5);

        int queries = 50;
        double[] batches = new double[5];
        for (int batch = 0; batch < batches.length; batch++) {
            long start = System.nanoTime();
            for (int i = 0; i < queries; i++) {
                if (model.recommend("known", 5).size() != 5) throw new AssertionError("Expected five tracks");
            }
            batches[batch] = (System.nanoTime() - start) / (queries * 1_000_000.0);
        }
        Arrays.sort(batches);
        System.out.printf(Locale.ROOT,
                "Median %.3f ms/query (range %.3f to %.3f across %d batches of %d)%n",
                batches[batches.length / 2], batches[0], batches[batches.length - 1], batches.length, queries);
    }
}
