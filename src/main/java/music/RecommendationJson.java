package music;

import java.util.List;

final class RecommendationJson {
    private RecommendationJson() {}

    static String encode(List<Recommender.Recommendation> picks) {
        // Field names and punctuation alone take over 64 characters per pick.
        // Limit the initial reservation to about one million characters for very large lists.
        var result = new StringBuilder(21 + 64 * Math.min(picks.size(), 16_384));
        result.append("{\"recommendations\":[");
        boolean first = true;
        for (var pick : picks) {
            if (!first) result.append(',');
            first = false;
            Track track = pick.track();
            result.append("{\"id\":");
            appendQuoted(result, track.id());
            result.append(",\"title\":");
            appendQuoted(result, track.title());
            result.append(",\"artist\":");
            appendQuoted(result, track.artist());
            result.append(",\"genre\":");
            appendQuoted(result, track.genre());
            result.append(",\"score\":").append(pick.score()).append(",\"explanation\":");
            appendQuoted(result, pick.reason());
            result.append('}');
        }
        return result.append("]}").toString();
    }

    static String quote(String value) {
        var result = new StringBuilder();
        appendQuoted(result, value);
        return result.toString();
    }

    private static void appendQuoted(StringBuilder result, String value) {
        result.append('"');
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch >= 0x20 && ch != '"' && ch != '\\') continue;
            result.append(value, start, i);
            if (ch < 0x20) {
                result.append("\\u00").append(Character.forDigit(ch >> 4, 16)).append(Character.forDigit(ch & 15, 16));
            } else {
                result.append('\\').append(ch);
            }
            start = i + 1;
        }
        result.append(value, start, value.length()).append('"');
    }
}
