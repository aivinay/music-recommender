package music;

import java.util.List;
import java.util.StringJoiner;

final class RecommendationJson {
    private RecommendationJson() {}

    static String encode(List<Recommender.Recommendation> picks) {
        var result = new StringJoiner(",", "{\"recommendations\":[", "]}");
        for (var pick : picks) {
            Track track = pick.track();
            result.add("{\"id\":" + quote(track.id()) + ",\"title\":" + quote(track.title())
                    + ",\"artist\":" + quote(track.artist()) + ",\"genre\":" + quote(track.genre())
                    + ",\"score\":" + pick.score() + ",\"explanation\":" + quote(pick.reason()) + "}");
        }
        return result.toString();
    }

    static String quote(String value) {
        var result = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            if (ch == '"' || ch == '\\') result.append('\\');
            if (ch < 0x20) result.append(String.format("\\u%04x", (int) ch));
            else result.append(ch);
        }
        return result.append('"').toString();
    }
}
