package music;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class RecommenderTest {
    private static final Track SEED = new Track("seed", "Night Train", "North", "Jazz");
    private static final Track PEER = new Track("peer", "Daylight", "West", "Soul");
    private static final Track GENRE = new Track("genre", "Skyline", "South", "jazz");
    private static final Track ARTIST = new Track("artist", "Tide", "NORTH", "Pop");
    private static final Track HIT = new Track("hit", "Cloud", "East", "Rock");

    public static void main(String[] args) {
        ranksForNewListeners();
        filtersPopularityRanking();
        exhaustsColdStartArtistsOnce();
        stopsAfterLastVisiblePick();
        usesTemporaryFavorites();
        checksOverlapForExclusiveHistory();
        explainsPeerFavorites();
        explainsPeerFavoriteWithLargerHistory();
        ranksWithUnplayedSeeds();
        ranksWhenAllPlayedTracksAreHeard();
        ranksWithHiddenPeerCandidates();
        countsNeighborsWithOnlyExcludedTracks();
        personalizedTopKMatchesFullRanking();
        limitsTracksPerArtist();
        cappedPersonalizedPicksMatchFullRanking();
        excludesHiddenTracks();
        combinesHistorySeedsAndHiddenTracks();
        matchesGenreAndArtist();
        preservesDisplayLabels();
        accountsForRepeatListens();
        discoversSongsThroughSimilarListeners();
        handlesEmptyResultsAndInvalidLimits();
        System.out.println("Recommender tests passed");
    }

    private static Recommender model(List<Track> tracks, List<Listening> history) {
        return new Recommender(new MusicData(tracks, history));
    }

    private static void usesTemporaryFavorites() {
        var engine = model(List.of(HIT, SEED, GENRE, ARTIST), List.of(new Listening("fan", "hit", 7)));
        var original = engine.recommend("new", 4);
        var seeded = engine.recommend("new", 4, 4, Set.of(), List.of("seed"));
        equal(List.of("genre", "artist", "hit"), ids(seeded));
        equal("Shares a genre with Night Train", seeded.get(0).reason());
        equal("Shares an artist with Night Train", seeded.get(1).reason());
        equal("Popular across listening history", seeded.get(2).reason());
        equal(seeded, engine.recommend("new", 4, 4, Set.of(), List.of("seed", "seed")));
        var originalFan = engine.recommend("fan", 4);
        var returning = engine.recommend("fan", 4, 4, Set.of(), List.of("hit", "seed"));
        // Seven stored plays contribute three times the log-weight of the single seed play.
        close(0.25 / 4, returning.get(0).score());
        equal(List.of("genre", "artist"), ids(returning));
        equal(returning, engine.recommend("fan", 4, 4, Set.of(), List.of("hit", "seed", "hit", "seed")));
        equal(original, engine.recommend("new", 4));
        try {
            engine.recommend("fan", 4, 4, Set.of(), List.of("hit", "missing"));
            throw new AssertionError("Accepted an unknown seed");
        } catch (IllegalArgumentException expected) {
            equal(true, expected.getMessage().contains("missing"));
        }
        equal(originalFan, engine.recommend("fan", 4));
    }

    private static void checksOverlapForExclusiveHistory() {
        var engine = model(List.of(HIT, SEED, PEER), List.of(new Listening("known", "hit", 1),
                new Listening("neighbor", "seed", 1), new Listening("neighbor", "peer", 1)));
        var disjoint = engine.recommend("known", 2);
        equal(List.of("peer", "seed"), ids(disjoint));
        for (var pick : disjoint) {
            close(0.10, pick.score());
            equal("Popular across listening history", pick.reason());
        }
        equal(disjoint, engine.recommend("known", 2, 2, Set.of(), List.of("hit")));
        var seeded = engine.recommend("known", 2, 2, Set.of(), List.of("seed"));
        equal(List.of("peer"), ids(seeded));
        close(0.10 + 0.45 / (2 * Math.sqrt(2)), seeded.get(0).score());
        equal("Played by listeners who also played Night Train", seeded.get(0).reason());
    }

    private static void explainsPeerFavorites() {
        var engine = model(List.of(SEED, PEER, HIT), List.of(new Listening("neighbor", "seed", 3),
                new Listening("neighbor", "peer", 3), new Listening("returning", "seed", 1)));
        var baseline = engine.recommend("returning", 1).get(0);
        var heardOnly = engine.recommend("returning", 1, 1, Set.of(), List.of("seed", "seed")).get(0);
        equal(new Recommender.Recommendation(baseline.track(), baseline.score(),
                "Played by listeners who also played Night Train"), heardOnly);
        var fresh = engine.recommend("new", 1, 1, Set.of(), List.of("seed")).get(0);
        equal("peer", fresh.track().id());
        equal("Played by listeners who also played Night Train", fresh.reason());
        var returning = engine.recommend("returning", 1, 1, Set.of(), List.of("hit")).get(0);
        equal("peer", returning.track().id());
        equal("Played by listeners with similar taste", returning.reason());
    }

    private static void explainsPeerFavoriteWithLargerHistory() {
        var engine = model(List.of(SEED, HIT, GENRE, PEER), List.of(
                new Listening("fan", "seed", 4), new Listening("fan", "hit", 1),
                new Listening("fan", "genre", 1), new Listening("neighbor", "seed", 1),
                new Listening("neighbor", "peer", 1)));
        var baseline = engine.recommend("fan", 1).get(0);
        equal(PEER, baseline.track());
        var seeded = engine.recommend("fan", 1, 1, Set.of(), List.of("seed")).get(0);
        equal(new Recommender.Recommendation(PEER, baseline.score(),
                "Played by listeners who also played Night Train"), seeded);
    }

    private static void ranksWithUnplayedSeeds() {
        var engine = model(List.of(SEED, GENRE, PEER, HIT), List.of(new Listening("neighbor", "seed", 1),
                new Listening("neighbor", "peer", 1)));
        var picks = engine.recommend("new", 4, 4, Set.of("hit"), List.of("genre"));
        equal(List.of("seed", "peer"), ids(picks));
        close(0.35, picks.get(0).score());
        equal("Shares a genre with Skyline", picks.get(0).reason());
        close(0.10, picks.get(1).score());
        var mixed = engine.recommend("new", 1, 1, Set.of(), List.of("genre", "seed")).get(0);
        equal(PEER, mixed.track());
        close(0.10 + 0.45 / (2 * Math.sqrt(2)), mixed.score());
        equal("Played by listeners who also played Night Train", mixed.reason());
    }

    private static void ranksWhenAllPlayedTracksAreHeard() {
        var engine = model(List.of(SEED, GENRE, ARTIST), List.of(
                new Listening("known", "seed", 1), new Listening("neighbor", "seed", 1)));
        equal(List.of(new Recommender.Recommendation(GENRE, 0.25, "Matches a genre you play: jazz"),
                        new Recommender.Recommendation(ARTIST, 0.20, "More from an artist you play: NORTH")),
                engine.recommend("known", 2));
    }

    private static void ranksWithHiddenPeerCandidates() {
        var engine = model(List.of(SEED, PEER, GENRE), List.of(new Listening("me", "seed", 1),
                new Listening("neighbor", "seed", 1), new Listening("neighbor", "peer", 1)));
        var genrePick = new Recommender.Recommendation(GENRE, 0.25, "Matches a genre you play: jazz");
        equal(List.of(genrePick), engine.recommend("me", 2, 2, Set.of("seed", "peer")));

        // Overlap alone does not establish coverage: the peer track is still eligible.
        var picks = engine.recommend("me", 2, 2, Set.of("seed"));
        equal(List.of("peer", "genre"), ids(picks));
        equal("Played by listeners with similar taste", picks.get(0).reason());
        close(0.45 / 2 + 0.10 * Math.log1p(1) / Math.log1p(2), picks.get(0).score());
        equal(genrePick, picks.get(1));
    }

    private static void countsNeighborsWithOnlyExcludedTracks() {
        var engine = model(List.of(SEED, PEER, HIT), List.of(new Listening("me", "seed", 1),
                new Listening("a", "seed", 1), new Listening("a", "peer", 1),
                new Listening("b", "seed", 1), new Listening("b", "hit", 1)));
        // Both neighbors have equal similarity, even though b has no eligible track.
        double score = 0.45 / (2 * Math.sqrt(2)) + 0.10 * Math.log1p(1) / Math.log1p(3);
        for (var favorites : List.of(List.<String>of(), List.of("seed"))) {
            var picks = engine.recommend("me", 3, 3, Set.of("hit"), favorites);
            equal(List.of("peer"), ids(picks));
            close(score, picks.get(0).score());
            equal(favorites.isEmpty() ? "Played by listeners with similar taste"
                    : "Played by listeners who also played Night Train", picks.get(0).reason());
        }
    }

    private static void ranksForNewListeners() {
        var engine = model(List.of(HIT, GENRE, PEER, SEED), List.of(
                new Listening("a", "seed", 3), new Listening("b", "seed", 4),
                new Listening("a", "hit", 6)));
        var result = engine.recommend("new", 4);
        equal(List.of("seed", "hit", "genre", "peer"), ids(result));
        var oversized = engine.recommend("another", Integer.MAX_VALUE, 4);
        equal(true, result == oversized);
        try {
            result.remove(0);
            throw new AssertionError("Modified the cached popularity ranking");
        } catch (UnsupportedOperationException expected) {
            equal(List.of("seed", "hit", "genre", "peer"), ids(oversized));
        }
        close(1.0, result.get(0).score());
        close(Math.log1p(6) / Math.log1p(7), result.get(1).score());
        close(0.0, result.get(2).score());
        equal(List.of("seed"), ids(engine.recommend("new", 1)));
    }

    private static void filtersPopularityRanking() {
        var engine = model(List.of(SEED, HIT, GENRE, ARTIST, PEER), List.of(
                new Listening("fan", "hit", 10), new Listening("fan", "seed", 5),
                new Listening("fan", "artist", 5)));
        // After hiding HIT, ARTIST wins the ID tie with SEED and fills their shared artist slot.
        var filtered = engine.recommend("new", 3, 1, Set.of("hit"));
        double score = Math.log1p(5) / Math.log1p(10);
        equal(List.of(new Recommender.Recommendation(ARTIST, score, "Popular across listening history"),
                new Recommender.Recommendation(GENRE, 0, "Explore an unplayed catalog track"),
                new Recommender.Recommendation(PEER, 0, "Explore an unplayed catalog track")), filtered);
        equal(List.of("hit", "artist", "seed"), ids(engine.recommend("another", 3)));
    }

    private static void exhaustsColdStartArtistsOnce() {
        var tracks = List.of(new Track("a", "A", "North", "Jazz"), new Track("b", "B", "NORTH", "Jazz"),
                new Track("c", "C", "West", "Jazz"), new Track("d", "D", "East", "Jazz"));
        var engine = model(tracks, List.of());
        var full = engine.recommend("new", tracks.size());
        // North fills on a, its final track b is skipped, and West's only track is hidden.
        equal(List.of(full.get(0), full.get(3)), engine.recommend("new", 5, 1, Set.of("c")));
        equal(full, engine.recommend("new", Integer.MAX_VALUE, Integer.MAX_VALUE - 1));
    }

    private static void stopsAfterLastVisiblePick() {
        var tracks = new ArrayList<Track>();
        for (int i = 0; i < 10_000; i++) {
            String id = Integer.toString(i);
            tracks.add(new Track(id, id, "Artist", "Genre"));
        }
        var engine = model(tracks, List.of());
        var full = engine.recommend("new", tracks.size());
        class CountingSet extends HashSet<String> {
            int checks;

            @Override public boolean contains(Object key) {
                checks++;
                return super.contains(key);
            }
        }
        var hidden = new CountingSet();
        for (var track : tracks) hidden.add(track.id());
        hidden.remove(full.get(0).track().id());
        equal(List.of(full.get(0)), engine.recommendWithValidatedFeedback("new", 5, 5, hidden, List.of()));
        equal(1, hidden.checks);

        hidden.remove(full.get(8).track().id());
        hidden.checks = 0;
        equal(List.of(full.get(0), full.get(8)), engine.recommendWithValidatedFeedback("new", 5, 5, hidden, List.of()));
        equal(9, hidden.checks);
        equal(List.of(full.get(0)), engine.recommendWithValidatedFeedback("new", 5, 1, hidden, List.of()));
    }

    private static void personalizedTopKMatchesFullRanking() {
        Track tied = new Track("genre2", "Second Skyline", "South", "jazz");
        var engine = model(List.of(SEED, PEER, GENRE, tied, ARTIST, HIT),
                List.of(new Listening("me", "artist", 1), new Listening("neighbor", "seed", 3),
                        new Listening("neighbor", "peer", 3)));
        var hidden = Set.of("hit");
        var seeds = List.of("seed");
        // Only three tracks are eligible, so this cap leaves their full ranking intact.
        var full = engine.recommend("me", 6, 5, hidden, seeds);
        equal(List.of("peer", "genre", "genre2"), ids(full));
        equal(full.get(1).score(), full.get(2).score());
        for (int limit : List.of(1, 2, 3, Integer.MAX_VALUE)) {
            equal(full.subList(0, Math.min(limit, full.size())),
                    engine.recommend("me", limit, Integer.MAX_VALUE, hidden, seeds));
        }
    }

    private static void limitsTracksPerArtist() {
        var tracks = List.of(new Track("a", "A", "North", "Jazz"), new Track("b", "B", "NORTH", "Jazz"),
                new Track("c", "C", "north", "Jazz"), new Track("d", "D", "West", "Folk"), SEED);
        var engine = model(tracks, List.of(new Listening("me", "seed", 1),
                new Listening("other", "a", 12), new Listening("other", "b", 10),
                new Listening("other", "c", 8)));
        for (String user : List.of("me", "new")) {
            var ranked = engine.recommend(user, 10);
            var west = ranked.stream().filter(pick -> pick.track().id().equals("d")).findFirst().orElseThrow();
            equal(List.of(ranked.get(0), west), engine.recommend(user, 3, 1));
            equal(List.of(ranked.get(0), ranked.get(1), west), engine.recommend(user, 3, 2));
        }
        for (int cap : List.of(0, -1)) {
            try {
                engine.recommend("me", 3, cap);
                throw new AssertionError("Accepted invalid artist limit " + cap);
            } catch (IllegalArgumentException expected) {
                // Only positive caps are supported.
            }
        }
    }

    private static void cappedPersonalizedPicksMatchFullRanking() {
        var tracks = List.of(SEED, HIT, new Track("a", "Early", "North", "Jazz"),
                new Track("b", "Tied", "NORTH", "Jazz"), new Track("z", "Popular", "north", "Jazz"),
                new Track("w", "Other artist", "West", "Folk"));
        var engine = model(tracks, List.of(new Listening("me", "hit", 1),
                new Listening("neighbor", "seed", 1), new Listening("neighbor", "z", 2)));
        var seeds = List.of("seed");
        for (var hidden : List.of(Set.<String>of(), Set.of("z"))) {
            var full = engine.recommend("me", tracks.size(), Integer.MAX_VALUE, hidden, seeds);
            equal(hidden.isEmpty() ? List.of("z", "a", "b", "w") : List.of("a", "b", "w"), ids(full));
            // Only the top North track survives the cap. Compare the score and explanation as well as the ID.
            equal(List.of(full.get(0), full.get(full.size() - 1)),
                    engine.recommend("me", 2, 1, hidden, seeds));
        }
    }

    private static void excludesHiddenTracks() {
        var engine = model(List.of(ARTIST, GENRE, HIT, SEED), List.of(new Listening("me", "seed", 4)));
        for (String user : List.of("me", "new")) {
            var full = engine.recommend(user, 4);
            String firstId = full.get(0).track().id();
            equal(full.subList(1, 3), engine.recommend(user, 2, 2, Set.of(firstId)));
            equal(List.of(), engine.recommend(user, 2, 1, Set.of("seed", "artist", "genre", "hit")));
            equal(full, engine.recommend(user, 4));
        }
        try {
            engine.recommend("me", 1, 1, Set.of("missing"));
            throw new AssertionError("Accepted an unknown hidden track");
        } catch (IllegalArgumentException expected) {
            equal(true, expected.getMessage().contains("missing"));
        }
    }

    private static void combinesHistorySeedsAndHiddenTracks() {
        var engine = model(List.of(SEED, HIT, GENRE), List.of(new Listening("me", "seed", 1)));
        equal(List.of(), engine.recommend("me", 2, 1, Set.of("genre"), List.of("hit")));
        equal(List.of("genre"), ids(engine.recommend("me", 2, 1, Set.of("seed", "hit"), List.of("hit"))));
        try {
            engine.recommend("me", 2, 1, Set.of("seed", "hit", "genre"), List.of("missing"));
            throw new AssertionError("Accepted an unknown seed when all tracks were hidden");
        } catch (IllegalArgumentException expected) {
            equal("Unknown seed track ID 'missing'", expected.getMessage());
        }
    }

    private static void matchesGenreAndArtist() {
        var engine = model(List.of(HIT, ARTIST, SEED, GENRE), List.of(
                new Listening("me", "seed", 7), new Listening("stranger", "hit", 100)));
        var result = engine.recommend("me", 10);
        // The stranger shares no tracks with me, so the hit gets only its popularity score.
        equal(List.of("genre", "artist", "hit"), ids(result));
        close(0.25, result.get(0).score());
        close(0.20, result.get(1).score());
        close(0.10, result.get(2).score());
        equal("Matches a genre you play: jazz", result.get(0).reason());
        equal("More from an artist you play: NORTH", result.get(1).reason());
    }

    private static void preservesDisplayLabels() {
        Track source = new Track("seed", "Origin", "İris", "INDIE");
        Track genre = new Track("g", "Genre match", "Elsewhere", "InDiE");
        Track artist = new Track("a", "Artist match", "i\u0307ris", "Pop");
        var engine = model(List.of(source, genre, artist), List.of(new Listening("fan", "seed", 1)));
        equal(List.of(new Recommender.Recommendation(genre, 0.25, "Matches a genre you play: InDiE"),
                      new Recommender.Recommendation(artist, 0.20, "More from an artist you play: i\u0307ris")),
                engine.recommend("fan", 2));
        equal(List.of(new Recommender.Recommendation(genre, 0.25, "Shares a genre with Origin"),
                      new Recommender.Recommendation(artist, 0.20, "Shares an artist with Origin")),
                engine.recommend("new", 2, 1, Set.of(), List.of("seed")));
    }

    private static void accountsForRepeatListens() {
        Track rock = new Track("rock", "Another Cloud", "Coast", "Rock");
        var engine = model(List.of(SEED, HIT, GENRE, rock), List.of(
                new Listening("me", "seed", 7), new Listening("me", "hit", 1)));
        var result = engine.recommend("me", 2);
        // log(1 + 7) is three times log(1 + 1), giving jazz three quarters of the profile.
        equal(List.of("genre", "rock"), ids(result));
        close(0.25 * 0.75, result.get(0).score());
        close(0.25 * 0.25, result.get(1).score());
    }

    private static void discoversSongsThroughSimilarListeners() {
        var tracks = new ArrayList<>(List.of(HIT, GENRE, PEER, SEED));
        var plays = new ArrayList<>(List.of(new Listening("me", "seed", 1),
                new Listening("neighbor", "seed", 10), new Listening("neighbor", "peer", 10),
                new Listening("stranger", "hit", 20)));
        var ranked = model(tracks, plays).recommend("me", 3);
        equal(List.of("peer", "genre", "hit"), ids(ranked));
        equal("Played by listeners with similar taste", ranked.get(0).reason());
        close(0.45 * 0.5 + 0.10 * Math.log1p(10) / Math.log1p(20), ranked.get(0).score());

        Collections.reverse(tracks);
        Collections.reverse(plays);
        equal(ranked, model(tracks, plays).recommend("me", 3));
    }

    private static void handlesEmptyResultsAndInvalidLimits() {
        var emptyHistory = model(List.of(SEED, HIT), List.of());
        var unexplored = emptyHistory.recommend("new", 20);
        equal(List.of("hit", "seed"), ids(unexplored));
        close(0.0, unexplored.get(0).score());
        equal(List.of(), model(List.of(), List.of()).recommend("new", 2));
        equal(List.of(), model(List.of(SEED), List.of(new Listening("me", "seed", 1)))
                .recommend("me", 3));
        var partial = model(List.of(SEED, HIT), List.of(new Listening("me", "seed", 1)));
        equal(List.of(), partial.recommend("me", 2, 2, Set.of(), List.of("hit")));
        equal(List.of("hit"), ids(partial.recommend("me", 2)));
        try {
            partial.recommend("me", 2, 2, Set.of(), List.of("hit", "missing"));
            throw new AssertionError("Accepted an unknown seed after the last unheard track");
        } catch (IllegalArgumentException expected) {
            equal("Unknown seed track ID 'missing'", expected.getMessage());
        }
        try {
            emptyHistory.recommend("new", 0);
            throw new AssertionError("Accepted a zero limit");
        } catch (IllegalArgumentException expected) {
            // The caller must supply a positive limit.
        }
    }

    private static List<String> ids(List<Recommender.Recommendation> recommendations) {
        return recommendations.stream().map(r -> r.track().id()).toList();
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void close(double expected, double actual) {
        if (!Double.isFinite(actual) || Math.abs(expected - actual) > 1e-9) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }
}
