package music;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.Set;

public final class Main {
    private static final String USAGE = """
            Usage: java -jar music-recommender.jar <command> [options]

              recommend USER    Rank unheard tracks for a listener
              hide USER TRACK   Hide a track for one listener (requires --feedback)
              unhide USER TRACK   Restore a track for one listener (requires --feedback)
              validate          Check server data or chronological event files
              serve             Serve JSON recommendations on loopback
              evaluate          Compare personalized and popularity rankings

            Options:
              --track=ID        Literal track ID for hide or unhide
              --listener=ID     Literal listener ID for recommend, hide, or unhide
              --limit N         Maximum recommendations (default 5)
              --seed-track ID   Favorite track for recommend (repeatable, also --seed-track=ID)
              --max-per-artist N  Maximum tracks per artist for recommend, evaluate, or serve (default unlimited)
              --port N          HTTP port for serve (default 8080, 0 for ephemeral)
              --expect-events-sha256 HEX  Verify the event file for validate or evaluate
              --expect-tracks-sha256 HEX  Verify the catalog before using it
              --expect-feedback-sha256 HEX  Require this checksum for --feedback in validate, serve, or recommend
              --expect-history-sha256 HEX  Verify aggregate history for validate, serve, recommend, or evaluate
              --tracks FILE     Track catalog (default examples/tracks.tsv)
              --listens FILE    Listening history (default examples/listens.tsv)
              --feedback FILE   Listener feedback for validate, serve, recommend, hide, and unhide
              --feedback-count  Report validated rows from --feedback FILE
              --feedback-listeners   Report distinct listeners from --feedback FILE
              --feedback-exclusions  Report distinct listener-track pairs from --feedback FILE
              --total-plays     Sum plays in aggregate listening history
              --event-listeners    Count distinct listeners in a validated event file
              --history-listeners  Count distinct listeners in aggregate listening history
              --catalog-coverage  Count distinct tracks in listening history or events
              --events FILE     Timestamped plays for chronological evaluation
              --format FORMAT   Output for recommend, evaluate, or validate: text (default) or json
              --cutoff TIME     Evaluation boundary with UTC offset (requires --events)
              --version         Print the packaged source revision and exit
              --help            Show usage
            """;

    private static final Set<String> VALUE_OPTIONS = Set.of(
            "--tracks", "--listens", "--feedback", "--format", "--events", "--cutoff",
            "--expect-tracks-sha256", "--expect-history-sha256", "--expect-feedback-sha256", "--expect-events-sha256",
            "--port", "--seed-track", "--max-per-artist", "--limit");

    private Main() {}

    public static void main(String[] args) {
        int status = run(args, System.out, System.err);
        if (status != 0) System.exit(status);
    }

    static String revision() {
        String revision = Main.class.getPackage().getImplementationVersion();
        return revision == null ? "unknown" : revision;
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0 || Arrays.asList(args).contains("--help")) {
            out.print(USAGE);
            return reportStatus(out, err);
        }

        if (args.length == 1 && args[0].equals("--version")) {
            out.println(revision());
            return reportStatus(out, err);
        }

        try {
            String user = null;
            String feedbackTrack = null;
            boolean validate = args[0].equals("validate");
            int next = 1;
            switch (args[0]) {
                case "recommend", "hide", "unhide" -> {
                    if (args.length < 2) throw new IllegalArgumentException(args[0] + " requires a listener ID");
                    user = args[next++];
                    if (user.startsWith("--listener=")) {
                        user = user.substring("--listener=".length());
                    } else if (user.isBlank() || user.startsWith("--")) {
                        throw new IllegalArgumentException(args[0] + " requires a listener ID");
                    }
                    user = MusicData.parseListenerId(user);
                    if (!args[0].equals("recommend")) {
                        if (next == args.length) throw new IllegalArgumentException(args[0] + " requires a track ID");
                        feedbackTrack = args[next++];
                        if (feedbackTrack.startsWith("--track=")) {
                            feedbackTrack = feedbackTrack.substring("--track=".length());
                        } else if (feedbackTrack.startsWith("--")) {
                            throw new IllegalArgumentException(args[0] + " requires a track ID");
                        }
                        if (feedbackTrack.isBlank()) throw new IllegalArgumentException("Track ID must not be blank");
                    }
                }
                case "serve", "validate", "evaluate" -> { }
                default -> throw new IllegalArgumentException("unknown command: " + args[0]);
            }

            Path tracks = Path.of("examples", "tracks.tsv");
            Path listens = null;
            Map<String, String> expectedDigests = new HashMap<>();
            Path events = null;
            Path feedback = null;
            Instant cutoff = null;
            List<String> seeds = new ArrayList<>();
            int limit = 5;
            int maxPerArtist = Integer.MAX_VALUE;
            boolean coverage = false;
            boolean jsonReport = false;
            int port = 8080;
            Set<String> seenOptions = new HashSet<>();
            while (next < args.length) {
                String option = args[next++];
                String value = null;
                if (option.startsWith("--seed-track=")) {
                    value = option.substring("--seed-track=".length());
                    option = "--seed-track";
                }
                if (!option.equals("--seed-track") && !seenOptions.add(option)) {
                    throw new IllegalArgumentException("Duplicate option: " + option);
                }
                if (option.equals("--feedback-count") || option.equals("--feedback-exclusions")
                        || option.equals("--feedback-listeners") || option.equals("--event-listeners") || option.equals("--history-listeners") || option.equals("--total-plays")) {
                    if (!validate) throw new IllegalArgumentException(option + " requires validate");
                    continue;
                }
                if (option.equals("--catalog-coverage")) {
                    if (!validate) throw new IllegalArgumentException("--catalog-coverage requires validate");
                    coverage = true;
                    continue;
                }
                if (!VALUE_OPTIONS.contains(option)) {
                    throw new IllegalArgumentException("unknown option: " + option);
                }
                if (value == null) {
                    if (next == args.length || args[next].startsWith("--")) {
                        throw new IllegalArgumentException("missing value for " + option);
                    }
                    value = args[next++];
                }
                if (feedbackTrack != null && !Set.of("--tracks", "--feedback", "--expect-tracks-sha256").contains(option)) {
                    throw new IllegalArgumentException("Unsupported " + args[0] + " option: " + option);
                }
                if (validate && !Set.of("--tracks", "--listens", "--feedback", "--events", "--format",
                        "--expect-tracks-sha256", "--expect-history-sha256", "--expect-feedback-sha256", "--expect-events-sha256").contains(option)) {
                    throw new IllegalArgumentException("Unsupported validate option: " + option);
                }
                switch (option) {
                    case "--tracks" -> tracks = parseDatasetPath(option, value);
                    case "--listens" -> listens = parseDatasetPath(option, value);
                    case "--feedback" -> {
                        if (args[0].equals("evaluate")) throw new IllegalArgumentException("--feedback requires validate, serve, recommend, hide, or unhide");
                        feedback = parseDatasetPath(option, value);
                    }
                    case "--format" -> {
                        if (!Set.of("recommend", "evaluate", "validate").contains(args[0])) {
                            throw new IllegalArgumentException("--format requires recommend, evaluate, or validate");
                        }
                        jsonReport = switch (value) {
                            case "json" -> true;
                            case "text" -> false;
                            default -> throw new IllegalArgumentException("--format requires text or json");
                        };
                    }
                    case "--events" -> events = parseDatasetPath(option, value);
                    case "--cutoff" -> {
                        try {
                            cutoff = OffsetDateTime.parse(value).toInstant();
                        } catch (DateTimeParseException e) {
                            throw new IllegalArgumentException("--cutoff requires an ISO-8601 timestamp with UTC offset");
                        }
                    }
                    case "--expect-events-sha256" -> {
                        if (!validate && !args[0].equals("evaluate")) {
                            throw new IllegalArgumentException(option + " requires validate or evaluate with --events");
                        }
                        expectedDigests.put(option, parseSha256(option, value));
                    }
                    case "--expect-tracks-sha256", "--expect-history-sha256" -> {
                        expectedDigests.put(option, parseSha256(option, value));
                    }
                    case "--expect-feedback-sha256" -> {
                        if (!Set.of("validate", "serve", "recommend").contains(args[0])) {
                            throw new IllegalArgumentException(option + " requires validate, serve, or recommend");
                        }
                        expectedDigests.put(option, parseSha256(option, value));
                    }
                    case "--port" -> {
                        if (!args[0].equals("serve")) throw new IllegalArgumentException("--port requires serve");
                        try {
                            port = Integer.parseInt(value);
                            if (port < 0 || port > 65535) throw new NumberFormatException();
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException("--port requires an integer from 0 to 65535");
                        }
                    }
                    case "--seed-track" -> {
                        if (!args[0].equals("recommend")) throw new IllegalArgumentException("--seed-track requires recommend");
                        seeds.add(value);
                    }
                    case "--max-per-artist" -> maxPerArtist = parsePositive(option, value);
                    case "--limit" -> limit = parsePositive(option, value);
                    default -> throw new IllegalArgumentException("unknown option: " + option);
                }
            }

            boolean reportArtistCap = seenOptions.contains("--max-per-artist");
            String capField = reportArtistCap ? ",\"maxPerArtist\":" + maxPerArtist : "";
            String expectedEvents = expectedDigests.get("--expect-events-sha256");
            if (expectedEvents != null && events == null) {
                throw new IllegalArgumentException("--expect-events-sha256 requires --events FILE");
            }
            String expectedTracks = expectedDigests.get("--expect-tracks-sha256");
            String expectedHistory = expectedDigests.get("--expect-history-sha256");
            String expectedFeedback = expectedDigests.get("--expect-feedback-sha256");
            if (expectedFeedback != null && feedback == null) {
                throw new IllegalArgumentException("--expect-feedback-sha256 requires --feedback FILE");
            }
            boolean reportTotal = seenOptions.contains("--total-plays");
            if (reportTotal && events != null) {
                throw new IllegalArgumentException("--total-plays cannot be combined with --events");
            }
            boolean countEventListeners = seenOptions.contains("--event-listeners");
            if (countEventListeners && events == null) {
                throw new IllegalArgumentException("--event-listeners requires --events FILE");
            }
            boolean countListeners = seenOptions.contains("--history-listeners");
            if (countListeners && events != null) {
                throw new IllegalArgumentException("--history-listeners cannot be combined with --events");
            }
            boolean feedbackCount = seenOptions.contains("--feedback-count");
            boolean feedbackExclusions = seenOptions.contains("--feedback-exclusions");
            boolean feedbackListeners = seenOptions.contains("--feedback-listeners");
            if (feedbackListeners && feedback == null) {
                throw new IllegalArgumentException("--feedback-listeners requires --feedback FILE");
            }
            if (feedbackExclusions && feedback == null) {
                throw new IllegalArgumentException("--feedback-exclusions requires --feedback FILE");
            }
            if (feedbackCount && feedback == null) {
                throw new IllegalArgumentException("--feedback-count requires --feedback FILE");
            }
            if (jsonReport || args[0].equals("recommend")) {
                out = new PrintStream(out, true, StandardCharsets.UTF_8);
            }

            if (feedbackTrack != null) {
                if (feedback == null) throw new IllegalArgumentException(args[0] + " requires --feedback FILE");
                var trackIds = MusicData.loadCatalogIds(tracks, expectedTracks);
                try {
                    MusicData.setTrackHidden(feedback, user, feedbackTrack, trackIds, args[0].equals("hide"));
                } catch (IOException e) {
                    err.println("Could not update feedback " + feedback + ": " + e.getMessage());
                    return 1;
                }
                return 0;
            }
            if (events != null || cutoff != null) {
                if (events != null && expectedHistory != null) {
                    throw new IllegalArgumentException("--expect-history-sha256 cannot be combined with --events");
                }
                if (validate) {
                    if (listens != null || feedback != null) {
                        throw new IllegalArgumentException("validate --events cannot be combined with --listens or --feedback");
                    }
                    var trackIds = MusicData.loadCatalogIds(tracks, expectedTracks);
                    var summary = new EventSummary(coverage, countEventListeners);
                    MusicData.forEachEvent(events, trackIds, summary::add, expectedEvents);
                    summary.print(out, trackIds.size(), jsonReport);
                    return reportStatus(out, err);
                }
                if (!args[0].equals("evaluate") || events == null || cutoff == null || listens != null) {
                    throw new IllegalArgumentException("Use --events and --cutoff together with evaluate, without --listens");
                }
                var catalog = MusicData.loadCatalog(tracks, expectedTracks);
                var report = Evaluator.evaluateDiscoveryFile(catalog, events, cutoff, limit, maxPerArtist, expectedEvents);
                if (jsonReport) {
                    String fields = ",\"cutoff\":\"" + cutoff + "\",\"missingTraining\":" + report.missingTraining()
                            + ",\"missingDiscovery\":" + report.missingDiscovery();
                    printJsonEvaluation(report.rankings(), limit, "chronological", fields + capField, out);
                    return reportStatus(out, err);
                }
                if (reportArtistCap) out.println("Max per artist: " + maxPerArtist);
                out.println("Eligible listeners: " + report.rankings().listeners());
                out.println("Skipped without training history: " + report.missingTraining());
                out.println("Skipped without future discovery: " + report.missingDiscovery());
                if (report.rankings().listeners() == 0) {
                    out.println("No eligible listeners at this cutoff.");
                } else {
                    printMetrics(report.rankings(), limit, out);
                }
                return reportStatus(out, err);
            }

            Path history = listens == null ? Path.of("examples", "listens.tsv") : listens;
            if (validate) {
                var trackIds = MusicData.loadCatalogIds(tracks, expectedTracks);
                Set<String> listeners = countListeners ? new HashSet<>() : Set.of();
                var plays = new LongSummaryStatistics();
                var summary = MusicData.forEachHistory(history, trackIds, row -> {
                    if (countListeners) listeners.add(row.userId());
                    if (reportTotal) plays.accept(row.plays());
                }, expectedHistory);
                var feedbackSummary = feedback == null ? new MusicData.FeedbackSummary(0, 0, 0)
                        : MusicData.validateFeedback(feedback, trackIds, feedbackExclusions, feedbackListeners, expectedFeedback);
                if (jsonReport) {
                    String extra = coverage ? ",\"tracksWithHistory\":" + summary.tracksWithHistory() : "";
                    if (reportTotal) extra += ",\"totalPlays\":" + plays.getSum();
                    if (countListeners) extra += ",\"historyListeners\":" + listeners.size();
                    if (feedbackCount) extra += ",\"feedbackRows\":" + feedbackSummary.rows();
                    if (feedbackExclusions) extra += ",\"feedbackExclusions\":" + feedbackSummary.exclusions();
                    if (feedbackListeners) extra += ",\"feedbackListeners\":" + feedbackSummary.listeners();
                    out.printf(Locale.ROOT, "{\"tracks\":%d,\"listeningRows\":%d%s}%n", trackIds.size(), summary.rows(), extra);
                } else {
                    out.printf(Locale.ROOT, "Valid dataset: %d tracks, %d listening rows.%n", trackIds.size(), summary.rows());
                    if (coverage) out.println("Catalog tracks with history: " + summary.tracksWithHistory());
                    if (reportTotal) out.println("Total plays: " + plays.getSum());
                    if (countListeners) out.println("History listeners: " + listeners.size());
                    if (feedbackCount) out.println("Feedback rows: " + feedbackSummary.rows());
                    if (feedbackExclusions) out.println("Feedback exclusions: " + feedbackSummary.exclusions());
                    if (feedbackListeners) out.println("Feedback listeners: " + feedbackSummary.listeners());
                }
                return reportStatus(out, err);
            }
            MusicData data = MusicData.load(tracks, history, expectedTracks, expectedHistory);
            if (args[0].equals("serve")) {
                Map<String, Set<String>> hidden = feedback == null ? Map.of()
                        : MusicData.loadHiddenTracksByListener(feedback, data.tracks(), expectedFeedback);
                try {
                    var server = RecommendationServer.start(new Recommender(data), port, limit,
                            reportArtistCap ? maxPerArtist : 0, hidden);
                    out.println("Listening on http://127.0.0.1:" + server.port());
                    if (out.checkError()) {
                        server.close();
                        err.println("Could not write the HTTP server startup URL to stdout");
                        return 1;
                    }
                    Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(1), "http-shutdown"));
                    return 0;
                } catch (IOException e) {
                    err.println("Could not start HTTP server on 127.0.0.1:" + port + ": " + e.getMessage());
                    return 1;
                }
            } else if (user == null) {
                var aggregate = Evaluator.evaluateAggregate(data, limit, maxPerArtist);
                if (jsonReport) {
                    printJsonEvaluation(aggregate.rankings(), limit, "aggregate",
                            ",\"insufficientHistory\":" + aggregate.insufficientHistory() + capField, out);
                } else {
                    if (reportArtistCap) out.println("Max per artist: " + maxPerArtist);
                    printEvaluation(aggregate, limit, out);
                }
            } else {
                Set<String> hidden = feedback == null ? Set.of() : MusicData.loadHiddenTracks(feedback, user, data.tracks(), expectedFeedback);
                var picks = new Recommender(data).recommend(user, limit, maxPerArtist, hidden, seeds);
                if (jsonReport) {
                    out.println(RecommendationJson.encode(picks));
                } else if (picks.isEmpty()) {
                    out.println("No eligible tracks available.");
                } else {
                    out.println("rank\tid\ttitle\tartist\tgenre\tscore\treason");
                    int rank = 0;
                    for (var pick : picks) {
                        Track track = pick.track();
                        out.printf(Locale.ROOT, "%d\t%s\t%s\t%s\t%s\t%.3f\t%s%n",
                                ++rank, track.id(), track.title(), track.artist(), track.genre(),
                                pick.score(), pick.reason());
                    }
                }
            }
            return reportStatus(out, err);
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 2;
        } catch (AccessDeniedException e) {
            err.println("Could not read music data: " + e.getFile() + ": access denied");
            return 1;
        } catch (NoSuchFileException e) {
            err.println("Could not read music data: " + e.getFile() + ": file not found");
            return 1;
        } catch (IOException e) {
            err.println("Could not read music data: " + e.getMessage());
            return 1;
        }
    }

    private static int reportStatus(PrintStream out, PrintStream err) {
        if (out.checkError()) {
            err.println("Could not write report to stdout");
            return 1;
        }
        return 0;
    }

    private static final class EventSummary {
        private long count;
        private Instant earliest = Instant.MAX;
        private Instant latest = Instant.MIN;

        private final Set<String> eventTracks;
        private final Set<String> eventListeners;

        EventSummary(boolean coverage, boolean countListeners) {
            eventListeners = countListeners ? new HashSet<>() : null;
            eventTracks = coverage ? new HashSet<>() : null;
        }

        void add(MusicData.PlayEvent event) {
            if (eventListeners != null) eventListeners.add(event.userId());
            if (eventTracks != null) eventTracks.add(event.trackId());
            Instant time = event.playedAt();
            if (time.isBefore(earliest)) earliest = time;
            if (time.isAfter(latest)) latest = time;
            count++;
        }

        void print(PrintStream out, int tracks, boolean json) {
            if (json) {
                String extra = eventTracks == null ? "" : ",\"tracksWithEvents\":" + eventTracks.size();
                if (eventListeners != null) extra += ",\"eventListeners\":" + eventListeners.size();
                out.printf(Locale.ROOT, "{\"tracks\":%d,\"events\":%d,\"earliestUtc\":%s,\"latestUtc\":%s%s}%n",
                        tracks, count, count == 0 ? "null" : "\"" + earliest + "\"",
                        count == 0 ? "null" : "\"" + latest + "\"", extra);
                return;
            }
            out.printf(Locale.ROOT, "Valid event dataset (tracks=%d, events=%d).%n", tracks, count);
            if (count == 0) out.println("UTC event range: empty");
            else out.printf("UTC event range: %s to %s%n", earliest, latest);
            if (eventTracks != null) out.println("Catalog tracks with events: " + eventTracks.size());
            if (eventListeners != null) out.println("Event listeners: " + eventListeners.size());
        }
    }

    private static Path parseDatasetPath(String option, String value) {
        if (value.isEmpty()) {
            throw new IllegalArgumentException(option + " requires a nonempty file path");
        }
        return Path.of(value);
    }

    private static String parseSha256(String option, String value) {
        if (!value.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException(option + " requires 64 hexadecimal digits");
        }
        return value;
    }

    private static int parsePositive(String option, String value) {
        try {
            int limit = Integer.parseInt(value);
            if (limit > 0) {
                return limit;
            }
        } catch (NumberFormatException ignored) {
            // Non-numeric and out-of-range values get the same usage hint.
        }
        throw new IllegalArgumentException(option + " requires a positive integer");
    }

    private static void printJsonEvaluation(Evaluator.Report report, int limit,
                                            String mode, String coverageFields, PrintStream out) {
        boolean measured = report.listeners() > 0;
        out.printf(Locale.ROOT, "{\"mode\":\"%s\",\"limit\":%d,\"eligibleListeners\":%d,"
                        + "\"personalized\":%s,\"popularity\":%s%s}%n",
                mode, limit, report.listeners(),
                jsonMetrics(measured, report.hitRate(), report.meanReciprocalRank()),
                jsonMetrics(measured, report.popularityHitRate(), report.popularityMeanReciprocalRank()), coverageFields);
    }

    private static String jsonMetrics(boolean measured, double hitRate, double mrr) {
        return "{\"hitRate\":" + (measured ? Double.toString(hitRate) : "null")
                + ",\"mrr\":" + (measured ? Double.toString(mrr) : "null") + "}";
    }

    private static void printEvaluation(Evaluator.AggregateReport aggregate, int limit, PrintStream out) {
        var report = aggregate.rankings();
        out.println("Skipped with insufficient history: " + aggregate.insufficientHistory());
        if (report.listeners() == 0) {
            out.println("Evaluation requires a listener with at least two distinct tracks.");
            return;
        }
        out.println("Evaluated listeners: " + report.listeners());
        printMetrics(report, limit, out);
    }

    private static void printMetrics(Evaluator.Report report, int limit, PrintStream out) {
        out.printf(Locale.ROOT, "model\thit_rate@%d\tmrr@%d%n", limit, limit);
        out.printf(Locale.ROOT, "personalized\t%.3f\t%.3f%n",
                report.hitRate(), report.meanReciprocalRank());
        out.printf(Locale.ROOT, "popularity\t%.3f\t%.3f%n",
                report.popularityHitRate(), report.popularityMeanReciprocalRank());
    }
}
