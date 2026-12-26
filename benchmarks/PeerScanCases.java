import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import music.Listening;
import music.MusicData;
import music.Recommender;
import music.Track;

class PeerScanCases {
    public static void main(String[] args) {
        var catalog = List.of(new Track("a", "A", "X", "Jazz"), new Track("b", "B", "X", "Jazz"));
        for (int peers : new int[]{1, 20_000}) {
            var plays = new ArrayList<Listening>();
            plays.add(new Listening("known", "a", 1));
            for (int i = 0; i < peers; i++) plays.add(new Listening("peer" + i, "a", 1));
            var model = new Recommender(new MusicData(catalog, plays));
            measure(model, peers, "known", Set.of(), List.of(), List.of("b"));
            measure(model, peers, "known", Set.of(), List.of("b"), List.of());
            measure(model, peers, "known", Set.of("b"), List.of(), List.of());
            measure(model, peers, "new", Set.of(), List.of("b"), List.of("a"));

            var disjointCatalog = List.of(catalog.get(0), new Track("b", "B", "Y", "Rock"));
            var disjointPlays = new ArrayList<Listening>();
            disjointPlays.add(new Listening("exclusive", "a", 1));
            for (int i = 0; i < peers; i++) disjointPlays.add(new Listening("peer" + i, "b", 1));
            var disjoint = new Recommender(new MusicData(disjointCatalog, disjointPlays));
            measure(disjoint, peers, "exclusive", Set.of(), List.of(), List.of("b"));

            var extendedCatalog = new ArrayList<>(catalog);
            extendedCatalog.add(new Track("c", "C", "X", "Jazz"));
            plays.add(new Listening("peer0", "b", 1));
            var feedbackModel = new Recommender(new MusicData(extendedCatalog, plays));
            measure(feedbackModel, peers, "known", Set.of("b"), List.of(), List.of("c"));
        }
    }

    private static void measure(Recommender model, int peers, String user, Set<String> hidden,
                                List<String> seeds, List<String> expected) {
        long[] times = new long[101];
        for (int i = -50; i < times.length; i++) {
            long start = System.nanoTime();
            var picks = model.recommend(user, 1, 1, hidden, seeds);
            long elapsed = System.nanoTime() - start;
            var ids = picks.stream().map(pick -> pick.track().id()).toList();
            if (!expected.equals(ids)) {
                throw new AssertionError("For " + user + " with seeds " + seeds + " and hidden " + hidden
                        + ", expected " + expected + " but got " + ids);
            }
            if (i >= 0) times[i] = elapsed;
        }
        Arrays.sort(times);
        System.out.printf("peers=%d user=%s hidden=%s seeds=%s expected=%s median=%d ns%n",
                peers, user, hidden, seeds, expected, times[times.length / 2]);
    }
}
