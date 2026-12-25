package music;

import java.util.List;

public final class RecommendationJsonTest {
    public static void main(String[] args) {
        var track = new Track("t0", "Café 🎵", "A\"B\\C", "Jazz");
        var pick = new Recommender.Recommendation(track, 0.25, "\tfirst\nlast\u001f");
        String object = "{\"id\":\"t0\",\"title\":\"Café 🎵\","
                + "\"artist\":\"A\\\"B\\\\C\",\"genre\":\"Jazz\",\"score\":0.25,"
                + "\"explanation\":\"\\u0009first\\u000alast\\u001f\"}";
        check(List.of(), "{\"recommendations\":[]}");
        check(List.of(pick), "{\"recommendations\":[" + object + "]}");
        check(List.of(pick, pick), "{\"recommendations\":[" + object + "," + object + "]}");
    }

    private static void check(List<Recommender.Recommendation> picks, String expected) {
        String actual = RecommendationJson.encode(picks);
        if (!expected.equals(actual)) throw new AssertionError(actual);
    }
}
