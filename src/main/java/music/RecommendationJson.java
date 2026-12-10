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
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"' || ch == '\\' || ch < 0x20) return quoteEscaped(value, i);
        }
        return '"' + value + '"';
    }

    private static String quoteEscaped(String value, int firstEscape) {
        var result = new StringBuilder().append('"').append(value, 0, firstEscape);
        for (int i = firstEscape; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"' || ch == '\\') result.append('\\');
            if (ch < 0x20) result.append(String.format("\\u%04x", (int) ch));
            else result.append(ch);
        }
        return result.append('"').toString();
    }
}
