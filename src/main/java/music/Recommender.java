package music;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** An in-memory recommender for a snapshot of a music catalog and listening history. */
public final class Recommender {
    public record Recommendation(Track track, double score, String reason) {}

    private static final Comparator<Recommendation> RANK_ORDER = Comparator
            .comparingDouble(Recommendation::score).reversed().thenComparing(pick -> pick.track().id());
    private static final String PEER_REASON = "Played by listeners with similar taste";
    // Map.getOrDefault takes a boxed value even when the key is present.
    private static final Double ZERO_SCORE = 0.0;
    private static final double PEER_WEIGHT = 0.45;
    private static final double GENRE_WEIGHT = 0.25;
    private static final double ARTIST_WEIGHT = 0.20;
    private static final double POPULARITY_WEIGHT = 0.10;

    private final Map<String, String> normalizedLabels;
    private final Map<String, Track> catalog = new TreeMap<>();
    private final Map<String, Map<String, Double>> listeners = new TreeMap<>();
    private final Set<String> listenersWithSharedTracks = new HashSet<>();
    private final Map<String, Double> profileNorms = new HashMap<>();
    private final Map<String, Double> popularity = new HashMap<>();

    private final List<Recommendation> popularityRanking;
    private final Map<String, Track> lastRankedTrackByArtist = new HashMap<>();
    private final int listeningRows;
    private final long historyPlays;

    int trackCount() {
        return catalog.size();
    }

    int tracksWithHistory() {
        return popularity.size();
    }

    int listenerCount() {
        return listeners.size();
    }

    int listeningRowCount() {
        return listeningRows;
    }

    long historyPlays() {
        return historyPlays;
    }

    public Recommender(MusicData data) {
        listeningRows = data.history().size();
        Map<String, String> labels = new HashMap<>();
        for (Track track : data.tracks()) {
            catalog.put(track.id(), track);
            labels.computeIfAbsent(track.artist(), label -> label.toLowerCase(Locale.ROOT));
            labels.computeIfAbsent(track.genre(), label -> label.toLowerCase(Locale.ROOT));
        }

        normalizedLabels = Map.copyOf(labels);

        Map<String, String> firstListenerByTrack = new HashMap<>();
        Map<String, Long> totalPlays = new HashMap<>();
        for (Listening row : data.history()) {
            Map<String, Double> vector = listeners.computeIfAbsent(row.userId(), id -> new TreeMap<>());
            vector.put(row.trackId(), Math.log1p(row.plays()));
            String first = firstListenerByTrack.putIfAbsent(row.trackId(), row.userId());
            // MusicData guarantees one history row per listener and track.
            if (first != null) {
                listenersWithSharedTracks.add(first);
                listenersWithSharedTracks.add(row.userId());
            }
            totalPlays.merge(row.trackId(), (long) row.plays(), Long::sum);
        }

        // Normalizing once makes each dot product a cosine similarity at query time.
        for (var listener : listeners.entrySet()) {
            var vector = listener.getValue();
            double norm = Math.sqrt(vector.values().stream().mapToDouble(w -> w * w).sum());
            profileNorms.put(listener.getKey(), norm);
            vector.replaceAll((id, weight) -> weight / norm);
        }
        var playStats = totalPlays.values().stream().mapToLong(Long::longValue).summaryStatistics();
        historyPlays = playStats.getSum();
        totalPlays.forEach((id, total) -> popularity.put(id, Math.log1p(total) / Math.log1p(playStats.getMax())));
        popularityRanking = catalog.values().stream().map(track -> {
            double score = popularity.getOrDefault(track.id(), ZERO_SCORE);
            return new Recommendation(track, score, popularityReason(score));
        }).sorted(RANK_ORDER).toList();
        for (var pick : popularityRanking) {
            Track track = pick.track();
            lastRankedTrackByArtist.put(normalizedLabels.get(track.artist()), track);
        }
    }

    /** Returns at most limit unheard tracks, in descending score order with ties broken by ID. */
    public List<Recommendation> recommend(String userId, int limit) {
        return recommend(userId, limit, Integer.MAX_VALUE);
    }

    /** Keeps at most maxPerArtist tracks per artist while preserving their ranking and scores. */
    public List<Recommendation> recommend(String userId, int limit, int maxPerArtist) {
        return recommend(userId, limit, maxPerArtist, Set.of());
    }

    /** Excludes the requesting listener's hidden tracks before filling the result list. */
    public List<Recommendation> recommend(String userId, int limit, int maxPerArtist, Set<String> hiddenTrackIds) {
        return recommend(userId, limit, maxPerArtist, hiddenTrackIds, List.of());
    }

    /** Gives each distinct unheard favorite one temporary play for this request. */
    public List<Recommendation> recommend(String userId, int limit, int maxPerArtist,
                                          Set<String> hiddenTrackIds, List<String> seedTrackIds) {
        validateHiddenTracks(hiddenTrackIds);
        return recommendWithValidatedFeedback(userId, limit, maxPerArtist, hiddenTrackIds, seedTrackIds);
    }

    void validateHiddenTracks(Set<String> hiddenTrackIds) {
        for (String id : hiddenTrackIds) {
            if (id == null || !catalog.containsKey(id)) {
                throw new IllegalArgumentException("Unknown hidden track ID '" + id + "'");
            }
        }
    }

    // The server validates its immutable feedback snapshot before accepting requests.
    List<Recommendation> recommendWithValidatedFeedback(String userId, int limit, int maxPerArtist,
                                                         Set<String> hiddenTrackIds, List<String> seedTrackIds) {
        if (maxPerArtist < 1) {
            throw new IllegalArgumentException("Maximum tracks per artist must be at least 1");
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("User ID must not be blank");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("Limit must be at least 1");
        }

        Map<String, Double> heard = profileWithSeeds(userId, seedTrackIds);
        if (allTracksExcluded(heard.keySet(), hiddenTrackIds)) return List.of();
        if (heard.isEmpty()) {
            return selectPopularityRanking(limit, maxPerArtist, hiddenTrackIds);
        }
        Map<String, Double> artists = new HashMap<>();
        Map<String, Double> genres = new HashMap<>();
        Set<String> favorites = Set.copyOf(seedTrackIds);
        Map<String, Track> artistSources = new HashMap<>();
        Map<String, Track> genreSources = new HashMap<>();
        double weightSum = heard.values().stream().mapToDouble(Double::doubleValue).sum();
        heard.forEach((id, weight) -> {
            Track track = catalog.get(id);
            String artistKey = normalizedLabels.get(track.artist());
            String genreKey = normalizedLabels.get(track.genre());
            if (!favorites.isEmpty()) {
                // Profile order is by track ID, so equally weighted sources have a stable tie break.
                artistSources.merge(artistKey, track,
                        (a, b) -> heard.get(a.id()) >= heard.get(b.id()) ? a : b);
                genreSources.merge(genreKey, track,
                        (a, b) -> heard.get(a.id()) >= heard.get(b.id()) ? a : b);
            }
            artists.merge(artistKey, weight / weightSum, Double::sum);
            genres.merge(genreKey, weight / weightSum, Double::sum);
        });

        Map<String, Double> peers = peerSupport(userId, heard, hiddenTrackIds, favorites);
        List<Recommendation> candidates = new ArrayList<>();
        CappedRanking capped = maxPerArtist < limit ? new CappedRanking(limit, maxPerArtist) : null;
        PriorityQueue<Recommendation> top = maxPerArtist >= limit && limit < catalog.size()
                ? new PriorityQueue<>(RANK_ORDER.reversed()) : null;
        for (Track track : catalog.values()) {
            if (heard.containsKey(track.id()) || hiddenTrackIds.contains(track.id())) {
                continue;
            }
            double popular = popularity.getOrDefault(track.id(), ZERO_SCORE);
            double peer = PEER_WEIGHT * peers.getOrDefault(track.id(), ZERO_SCORE);
            String artistKey = normalizedLabels.get(track.artist());
            String genreKey = normalizedLabels.get(track.genre());
            double genre = GENRE_WEIGHT * genres.getOrDefault(genreKey, ZERO_SCORE);
            double artist = ARTIST_WEIGHT * artists.getOrDefault(artistKey, ZERO_SCORE);
            double baseline = POPULARITY_WEIGHT * popular;
            double score = peer + genre + artist + baseline;
            if (capped != null && !capped.makeRoom(artistKey, score)) continue;
            if (top != null && top.size() == limit) {
                // The catalog iterates in ascending ID order, so an equal score loses the tie.
                if (Double.compare(score, top.element().score()) <= 0) continue;
                top.remove();
            }
            String reason = strongestReason(track, peer, genre, artist, baseline, favorites,
                    genreSources.get(genreKey), artistSources.get(artistKey));
            var pick = new Recommendation(track, score, reason);
            if (capped != null) capped.add(artistKey, pick);
            else if (top != null) top.add(pick);
            else candidates.add(pick);
        }
        if (top != null) candidates.addAll(top);
        List<Recommendation> selected;
        if (capped != null) {
            selected = List.copyOf(capped.ranked);
        } else {
            candidates.sort(RANK_ORDER);
            selected = List.copyOf(candidates);
        }
        if (favorites.isEmpty()) return selected;
        return selected.stream().map(pick -> pick.reason().equals(PEER_REASON)
                ? explainPeerPick(pick, userId, heard, favorites) : pick).toList();
    }

    private final class CappedRanking {
        private final int limit;
        private final int maxPerArtist;
        private final TreeSet<Recommendation> ranked = new TreeSet<>(RANK_ORDER);
        private final Map<String, PriorityQueue<Recommendation>> byArtist = new HashMap<>();

        CappedRanking(int limit, int maxPerArtist) {
            this.limit = limit;
            this.maxPerArtist = maxPerArtist;
        }

        boolean makeRoom(String artist, double score) {
            var group = byArtist.get(artist);
            Recommendation worst;
            if (group != null && group.size() == maxPerArtist) {
                // Only a replacement within this artist can respect the cap.
                worst = group.element();
            } else if (ranked.size() == limit) {
                worst = ranked.last();
                artist = normalizedLabels.get(worst.track().artist());
                group = byArtist.get(artist);
            } else {
                return true;
            }
            // Tracks arrive in ascending ID order, so a later equal score cannot win.
            if (Double.compare(score, worst.score()) <= 0) return false;
            ranked.remove(worst);
            group.remove(); // The global worst is also its artist's worst.
            if (group.isEmpty()) byArtist.remove(artist);
            return true;
        }

        void add(String artist, Recommendation pick) {
            ranked.add(pick);
            byArtist.computeIfAbsent(artist, key -> new PriorityQueue<>(1, RANK_ORDER.reversed())).add(pick);
        }
    }

    private boolean allTracksExcluded(Set<String> heard, Set<String> hidden) {
        int unheard = catalog.size() - heard.size();
        if (unheard == 0 || hidden.size() == catalog.size()) return true;
        if (hidden.size() < unheard) return false;
        for (String id : hidden) {
            if (!heard.contains(id)) unheard--;
        }
        return unheard == 0;
    }

    private Recommendation explainPeerPick(Recommendation pick, String user, Map<String, Double> profile,
                                           Set<String> favorites) {
        String source = profile.size() == 1 ? profile.keySet().iterator().next()
                : strongestPeerSource(pick.track().id(), user, profile);
        if (source == null || !favorites.contains(source)) return pick;
        return new Recommendation(pick.track(), pick.score(), "Played by listeners who also played " + catalog.get(source).title());
    }

    private String strongestPeerSource(String candidateId, String user, Map<String, Double> profile) {
        // Decompose the peer score numerator by shared track. The denominator is common to all sources.
        Map<String, Double> contributions = new TreeMap<>();
        for (var entry : listeners.entrySet()) {
            if (entry.getKey().equals(user)) continue;
            var neighbor = entry.getValue();
            Double candidateWeight = neighbor.get(candidateId);
            if (candidateWeight == null) continue;
            boolean profileIsSmaller = profile.size() <= neighbor.size();
            var smaller = profileIsSmaller ? profile : neighbor;
            var larger = profileIsSmaller ? neighbor : profile;
            for (var play : smaller.entrySet()) {
                Double sharedWeight = larger.get(play.getKey());
                if (sharedWeight != null) {
                    contributions.merge(play.getKey(), play.getValue() * sharedWeight * candidateWeight, Double::sum);
                }
            }
        }
        String source = null;
        double strongest = 0;
        for (var contribution : contributions.entrySet()) {
            if (contribution.getValue() > strongest) {
                strongest = contribution.getValue();
                source = contribution.getKey();
            }
        }
        return source;
    }

    private List<Recommendation> selectPopularityRanking(int limit, int maxPerArtist, Set<String> hiddenTrackIds) {
        int resultSize = Math.min(limit, popularityRanking.size() - hiddenTrackIds.size());
        if (hiddenTrackIds.isEmpty() && maxPerArtist >= resultSize) {
            if (resultSize == popularityRanking.size()) return popularityRanking;
            return List.copyOf(popularityRanking.subList(0, resultSize));
        }
        Map<String, Integer> selectedByArtist = new HashMap<>();
        int remainingArtists = lastRankedTrackByArtist.size();
        List<Recommendation> selected = new ArrayList<>();
        for (Recommendation candidate : popularityRanking) {
            Track track = candidate.track();
            boolean visible = !hiddenTrackIds.contains(track.id());
            if (maxPerArtist < resultSize) {
                String artist = normalizedLabels.get(track.artist());
                int count = selectedByArtist.getOrDefault(artist, 0);
                if (count == maxPerArtist) continue;
                if (visible) selectedByArtist.put(artist, ++count);
                // An artist can contribute no more picks once full or past its last ranked track.
                if (count == maxPerArtist || track.equals(lastRankedTrackByArtist.get(artist))) remainingArtists--;
            }
            if (visible) selected.add(candidate);
            if (selected.size() == resultSize || remainingArtists == 0) break;
        }
        return List.copyOf(selected);
    }

    private Map<String, Double> profileWithSeeds(String userId, List<String> seeds) {
        Map<String, Double> history = listeners.getOrDefault(userId, Map.of());
        if (seeds.isEmpty()) return history;

        Map<String, Double> profile = null;
        // Put the one-play weight on the same scale as the normalized history.
        double seedWeight = Math.log1p(1) / profileNorms.getOrDefault(userId, 1.0);
        for (String id : seeds) {
            if (id == null || !catalog.containsKey(id)) {
                throw new IllegalArgumentException("Unknown seed track ID '" + id + "'");
            }
            if (history.containsKey(id)) continue;
            if (profile == null) profile = new TreeMap<>(history);
            profile.putIfAbsent(id, seedWeight);
        }
        if (profile == null) return history;
        double norm = Math.sqrt(profile.values().stream().mapToDouble(w -> w * w).sum());
        profile.replaceAll((id, weight) -> weight / norm);
        return profile;
    }

    private boolean allPlayedTracksExcluded(Set<String> heard, Set<String> hidden) {
        if ((long) heard.size() + hidden.size() < popularity.size()) return false;
        for (String id : popularity.keySet()) {
            if (!heard.contains(id) && !hidden.contains(id)) return false;
        }
        return true;
    }

    private boolean canOverlapPeer(String userId, Set<String> favorites) {
        if (listenersWithSharedTracks.contains(userId)) return true;
        if (favorites.isEmpty()) return false;
        // An exclusive listener can still seed a track played by someone else.
        var history = listeners.getOrDefault(userId, Map.of());
        for (String id : favorites) {
            if (popularity.containsKey(id) && !history.containsKey(id)) return true;
        }
        return false;
    }

    private Map<String, Double> peerSupport(String userId, Map<String, Double> heard, Set<String> hidden,
                                            Set<String> favorites) {
        if (allPlayedTracksExcluded(heard.keySet(), hidden)) {
            return Map.of();
        }
        if (!canOverlapPeer(userId, favorites)) {
            return Map.of();
        }
        Map<String, Double> support = new HashMap<>();
        double similaritySum = 0;
        for (var entry : listeners.entrySet()) {
            if (entry.getKey().equals(userId)) {
                continue;
            }
            Map<String, Double> neighbor = entry.getValue();
            double similarity = heard.size() < neighbor.size()
                    ? dotProduct(heard, neighbor) : dotProduct(neighbor, heard);
            if (similarity > 0) {
                similaritySum += similarity;
                for (var play : neighbor.entrySet()) {
                    String id = play.getKey();
                    if (!hidden.contains(id) && !heard.containsKey(id)) {
                        support.merge(id, similarity * play.getValue(), Double::sum);
                    }
                }
            }
        }
        // A single weak match should contribute less than a strongly matching peer group.
        double denominator = Math.max(1.0, similaritySum);
        support.replaceAll((id, sum) -> sum / denominator);
        return support;
    }

    private static double dotProduct(Map<String, Double> smaller, Map<String, Double> larger) {
        // Both profiles iterate in track ID order, so shared terms keep the same summation order.
        double sum = 0;
        for (var play : smaller.entrySet()) {
            sum += play.getValue() * larger.getOrDefault(play.getKey(), ZERO_SCORE);
        }
        return sum;
    }

    private static String strongestReason(Track track, double peer, double genre, double artist, double popular,
                                          Set<String> favorites, Track genreSource, Track artistSource) {
        double strongest = Math.max(Math.max(peer, genre), Math.max(artist, popular));
        if (strongest > 0 && strongest == peer) {
            return PEER_REASON;
        }
        if (strongest > 0 && strongest == genre) {
            if (genreSource != null && favorites.contains(genreSource.id())) {
                return "Shares a genre with " + genreSource.title();
            }
            return "Matches a genre you play: " + track.genre();
        }
        if (strongest > 0 && strongest == artist) {
            if (artistSource != null && favorites.contains(artistSource.id())) {
                return "Shares an artist with " + artistSource.title();
            }
            return "More from an artist you play: " + track.artist();
        }
        return popularityReason(popular);
    }

    private static String popularityReason(double popular) {
        return popular > 0 ? "Popular across listening history" : "Explore an unplayed catalog track";
    }
}
