package music;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** A snapshot of the catalog and its aggregated listening history. */
public record MusicData(List<Track> tracks, List<Listening> history) {
    public MusicData {
        tracks = List.copyOf(tracks);
        Set<String> trackIds = catalogIds(tracks);
        history = List.copyOf(history);
        Map<String, Set<String>> seen = new HashMap<>();
        for (Listening row : history) validateHistoryRow(row, trackIds, seen);
    }

    static Set<String> catalogIds(List<Track> tracks) {
        Set<String> ids = new HashSet<>();
        for (Track track : tracks) {
            if (!ids.add(track.id())) {
                throw new IllegalArgumentException("Duplicate track ID '" + track.id() + "'");
            }
        }
        return ids;
    }

    private static void validateHistoryRow(Listening row, Set<String> trackIds, Map<String, Set<String>> seen) {
        if (!trackIds.contains(row.trackId())) {
            throw new IllegalArgumentException("Unknown track ID '" + row.trackId() + "'");
        }
        if (!seen.computeIfAbsent(row.trackId(), id -> new HashSet<>()).add(row.userId())) {
            throw new IllegalArgumentException("Duplicate history for user '" + row.userId()
                    + "' and track '" + row.trackId() + "'");
        }
    }

    private record UserTrack(String userId, String trackId) {}

    @FunctionalInterface
    private interface RowConsumer<T> {
        void accept(T row) throws IOException;
    }

    static List<Track> loadCatalog(Path catalog) throws IOException {
        return loadCatalog(catalog, null);
    }

    static List<Track> loadCatalog(Path catalog, String expectedSha256) throws IOException {
        List<Track> tracks = new ArrayList<>();
        readCatalog(catalog, expectedSha256, tracks::add);
        return tracks;
    }

    static Set<String> loadCatalogIds(Path catalog, String expectedSha256) throws IOException {
        return readCatalog(catalog, expectedSha256, track -> {});
    }

    /** Streams validated tracks to the consumer and returns their IDs for checking related rows. */
    static Set<String> readCatalog(Path catalog, String expectedSha256, Consumer<Track> consume) throws IOException {
        Set<String> ids = new HashSet<>();
        forEachRow(catalog, "id\ttitle\tartist\tgenre", fields -> {
            Track track = new Track(fields[0], fields[1], fields[2], fields[3]);
            if (!ids.add(track.id())) {
                throw new IllegalArgumentException("Duplicate track ID '" + track.id() + "'");
            }
            consume.accept(track);
        }, expectedSha256);
        return ids;
    }

    public static MusicData load(Path catalog, Path history) throws IOException {
        return load(catalog, history, null, null);
    }

    /**
     * Loads a catalog and aggregate history, verifying each non-null expected SHA-256
     * against the bytes read from its file. Both pins must be null or 64 hexadecimal digits.
     * A catalog mismatch is reported before the history file is opened.
     */
    public static MusicData load(Path catalog, Path history, String expectedTracksSha256, String expectedHistorySha256)
            throws IOException {
        if (expectedTracksSha256 != null) {
            parseSha256("expectedTracksSha256", expectedTracksSha256);
        }
        if (expectedHistorySha256 != null) {
            parseSha256("expectedHistorySha256", expectedHistorySha256);
        }
        List<Track> tracks = new ArrayList<>();
        Set<String> trackIds = readCatalog(catalog, expectedTracksSha256, tracks::add);
        List<Listening> rows = new ArrayList<>();
        forEachHistory(history, trackIds, rows::add, expectedHistorySha256);
        return new MusicData(tracks, rows);
    }

    static String parseSha256(String label, String value) {
        if (!value.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException(label + " requires 64 hexadecimal digits");
        }
        return value;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    record HistorySummary(long rows, int tracksWithHistory) {}

    static HistorySummary forEachHistory(Path history, Set<String> trackIds, Consumer<Listening> consume,
                                         String expectedSha256) throws IOException {
        Map<String, Set<String>> seen = new HashMap<>();
        long rows = forEachRow(history, "user_id\ttrack_id\tplays", fields -> {
            Listening row = new Listening(fields[0], fields[1], parsePlays(fields[2]));
            validateHistoryRow(row, trackIds, seen);
            consume.accept(row);
        }, expectedSha256);
        return new HistorySummary(rows, seen.size());
    }

    /** One play in a chronological evaluation, with the supplied offset resolved to UTC. */
    public record PlayEvent(String userId, String trackId, Instant playedAt) {
        public PlayEvent {
            if (userId == null || userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
            if (trackId == null || trackId.isBlank()) throw new IllegalArgumentException("trackId must not be blank");
            if (playedAt == null) throw new IllegalArgumentException("playedAt is required");
        }
    }

    public static List<PlayEvent> loadEvents(Path events, List<Track> catalog) throws IOException {
        List<PlayEvent> plays = new ArrayList<>();
        forEachEvent(events, catalog, plays::add);
        return List.copyOf(plays);
    }

    static void forEachEvent(Path events, List<Track> catalog, Consumer<PlayEvent> consume) throws IOException {
        forEachEvent(events, catalog, consume, null);
    }

    static void forEachEvent(Path events, List<Track> catalog, Consumer<PlayEvent> consume, String expectedSha256)
            throws IOException {
        forEachEvent(events, catalogIds(catalog), consume, expectedSha256);
    }

    static void forEachEvent(Path events, Set<String> trackIds, Consumer<PlayEvent> consume, String expectedSha256)
            throws IOException {
        forEachRow(events, "user_id\ttrack_id\tplayed_at", fields -> {
            if (!trackIds.contains(fields[1])) {
                throw new IllegalArgumentException("Unknown track ID '" + fields[1] + "'");
            }
            try {
                Instant playedAt = OffsetDateTime.parse(fields[2]).toInstant();
                consume.accept(new PlayEvent(fields[0], fields[1], playedAt));
            } catch (DateTimeParseException error) {
                throw new IllegalArgumentException("Expected ISO-8601 played_at with an explicit UTC offset, found '"
                        + fields[2] + "'", error);
            }
        }, expectedSha256);
    }

    /** Reads hidden tracks for one listener from a shared feedback table. */
    static Set<String> loadHiddenTracks(Path feedback, String userId, List<Track> catalog, String expectedSha256) throws IOException {
        Set<String> hidden = new HashSet<>();
        forEachFeedback(feedback, feedbackTrackIds(catalog), row -> {
            if (row.userId().equals(userId)) {
                hidden.add(row.trackId());
            }
        }, expectedSha256);
        return hidden;
    }

    static Map<String, Set<String>> loadHiddenTracksByListener(Path feedback, List<Track> catalog,
                                                              String expectedSha256) throws IOException {
        Map<String, Set<String>> hidden = new HashMap<>();
        forEachFeedback(feedback, feedbackTrackIds(catalog), row -> {
            hidden.computeIfAbsent(row.userId(), id -> new HashSet<>()).add(row.trackId());
        }, expectedSha256);
        hidden.replaceAll((id, tracks) -> Set.copyOf(tracks));
        return Map.copyOf(hidden);
    }

    record FeedbackSummary(long rows, int exclusions, int listeners) {}

    static FeedbackSummary validateFeedback(Path feedback, Set<String> trackIds, boolean countExclusions,
                                            boolean countListeners, String expectedSha256) throws IOException {
        Set<UserTrack> pairs = countExclusions ? new HashSet<>() : Set.of();
        Set<String> listeners = countListeners ? new HashSet<>() : Set.of();
        long rows = forEachFeedback(feedback, trackIds, row -> {
            if (countExclusions) pairs.add(row);
            if (countListeners) listeners.add(row.userId());
        }, expectedSha256);
        return new FeedbackSummary(rows, pairs.size(), listeners.size());
    }

    private static Set<String> feedbackTrackIds(List<Track> catalog) {
        Set<String> trackIds = new HashSet<>();
        for (Track track : catalog) {
            trackIds.add(track.id());
        }
        return trackIds;
    }

    private static long forEachFeedback(Path feedback, Set<String> trackIds, RowConsumer<UserTrack> consume,
                                        String expectedSha256) throws IOException {
        return forEachRow(feedback, "user_id\ttrack_id", fields -> {
            if (!trackIds.contains(fields[1])) {
                throw new IllegalArgumentException("Unknown track ID '" + fields[1] + "'");
            }
            consume.accept(new UserTrack(fields[0], fields[1]));
        }, expectedSha256);
    }

    static String parseListenerId(String value) {
        if (value.isBlank()) throw new IllegalArgumentException("User ID must not be blank");
        if (!value.equals(value.strip())) {
            throw new IllegalArgumentException("User ID must not have leading or trailing whitespace");
        }
        if (containsTsvDelimiter(value)) {
            throw new IllegalArgumentException("User ID must not contain tabs or line breaks");
        }
        return value;
    }

    private static boolean containsTsvDelimiter(String value) {
        return value.indexOf('\t') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0;
    }

    static void setTrackHidden(Path feedback, String user, String trackId, List<Track> catalog, boolean hidden)
            throws IOException {
        setTrackHidden(feedback, user, trackId, feedbackTrackIds(catalog), hidden);
    }

    static synchronized void setTrackHidden(Path feedback, String user, String trackId, Set<String> trackIds, boolean hidden)
            throws IOException {
        parseListenerId(user);
        if (!trackIds.contains(trackId)) {
            throw new IllegalArgumentException("Unknown track ID '" + trackId + "'");
        }
        try {
            var attributes = Files.readAttributes(feedback, BasicFileAttributes.class);
            if (attributes.isDirectory()) {
                throw new IOException(feedback + ": expected a TSV file, found a directory");
            }
            if (!attributes.isRegularFile()) {
                throw new IOException(feedback + ": feedback updates require a regular file");
            }
        } catch (NoSuchFileException absent) {
            // A first hide can initialize a missing feedback file.
        }
        Path target = feedback.toAbsolutePath();
        if (Files.isSymbolicLink(target)) target = target.toRealPath();
        Path lock = target.resolveSibling(target.getFileName() + ".lock");
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var held = channel.lock()) {
            UserTrack entry = new UserTrack(user, trackId);
            boolean existing = true;
            boolean[] found = {false};
            try {
                forEachFeedback(target, trackIds, row -> {
                    if (entry.equals(row)) found[0] = true;
                }, null);
            } catch (NoSuchFileException absent) {
                existing = false;
            }
            if (found[0] == hidden) return;

            Path temp = Files.createTempFile(target.getParent(), ".feedback-", ".tmp");
            try {
                try (var writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                    writer.write("user_id\ttrack_id\n");
                    if (existing) {
                        forEachFeedback(target, trackIds, row -> {
                            if (!entry.equals(row)) {
                                writer.write(row.userId() + "\t" + row.trackId() + "\n");
                            }
                        }, null);
                    }
                    if (hidden) writer.write(user + "\t" + trackId + "\n");
                }
                if (existing && Files.getFileStore(temp).supportsFileAttributeView(PosixFileAttributeView.class)) {
                    var original = Files.getFileAttributeView(target, PosixFileAttributeView.class).readAttributes();
                    var replacement = Files.getFileAttributeView(temp, PosixFileAttributeView.class);
                    if (!replacement.readAttributes().group().equals(original.group())) {
                        replacement.setGroup(original.group());
                    }
                    replacement.setPermissions(original.permissions());
                }
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }

    private static int parsePlays(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Expected a positive integer for plays, found '" + value + "'", error);
        }
    }

    private static void rejectDirectory(Path path) throws IOException {
        if (Files.isDirectory(path)) {
            throw new IOException(path + ": expected a TSV file, found a directory");
        }
    }

    // Valid UTF-8 never decodes to an unpaired surrogate. Mark decoding errors so that
    // read-ahead cannot attribute a later row's error to the current row.
    private static final char MALFORMED_UTF8 = '\uD800';

    private static String readUtf8Line(BufferedReader reader, Path path, long lineNumber) throws IOException {
        String line = reader.readLine();
        if (line != null && line.indexOf(MALFORMED_UTF8) >= 0
                && line.codePoints().anyMatch(codePoint -> codePoint == MALFORMED_UTF8)) {
            throw new IOException(path + ":" + lineNumber + ": Expected UTF-8 text");
        }
        return line;
    }

    private static long forEachRow(Path path, String header, RowConsumer<String[]> consume) throws IOException {
        return forEachRow(path, header, consume, null);
    }

    private static long forEachRow(Path path, String header, RowConsumer<String[]> consume, String expectedSha256)
            throws IOException {
        rejectDirectory(path);
        MessageDigest digest = expectedSha256 == null ? null : sha256();
        String[] columns = header.split("\t");
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE).replaceWith(String.valueOf(MALFORMED_UTF8));
        try (var input = Files.newInputStream(path);
             var reader = new BufferedReader(new InputStreamReader(
                     digest == null ? input : new DigestInputStream(input, digest), decoder))) {
            String firstLine = readUtf8Line(reader, path, 1);
            if (!header.equals(firstLine) && !("\uFEFF" + header).equals(firstLine)) {
                throw new IOException(path + ":1: Expected tab-separated header " + String.join(", ", columns));
            }
            String line;
            long lineNumber = 1;
            while ((line = readUtf8Line(reader, path, lineNumber + 1)) != null) {
                lineNumber++;
                String[] fields = line.split("\t", -1);
                try {
                    if (fields.length != columns.length) {
                        throw new IllegalArgumentException("Expected " + columns.length + " tab-separated fields");
                    }
                    for (int i = 0; i < fields.length; i++) {
                        fields[i] = fields[i].strip();
                        if (fields[i].isEmpty()) {
                            throw new IllegalArgumentException("Missing " + columns[i]);
                        }
                    }
                    consume.accept(fields);
                } catch (IllegalArgumentException error) {
                    throw new IOException(path + ":" + lineNumber + ": " + error.getMessage(), error);
                }
            }
            if (digest != null) {
                String actual = HexFormat.of().formatHex(digest.digest());
                if (!actual.equalsIgnoreCase(expectedSha256)) {
                    throw new IOException(path + ": expected SHA-256 " + expectedSha256 + ", actual " + actual);
                }
            }
            return lineNumber - 1;
        }
    }
}
