package music;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.time.Instant;

// After make test: java -cp build/benchmark-classes:build/music-recommender.jar music.TrainingOnlyAllocations
public final class TrainingOnlyAllocations {
    public static void main(String[] args) {
        var builder = new DiscoverySplit.Builder(Instant.EPOCH);
        var beforeCutoff = Instant.EPOCH.minusSeconds(1);
        for (int i = 0; i < 50_000; i++) {
            builder.add(new MusicData.PlayEvent("listener", "t" + i, beforeCutoff));
        }
        measure("Training only", builder);
        builder.add(new MusicData.PlayEvent("listener", "t0", Instant.EPOCH));
        measure("One repeat at cutoff", builder);
        builder.add(new MusicData.PlayEvent("newcomer", "t0", Instant.EPOCH));
        measure("Disjoint listeners", builder);
    }

    private static void measure(String scenario, DiscoverySplit.Builder builder) {
        System.out.println(scenario);
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        if (meter == null || !meter.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("This benchmark requires thread allocation counters");
        }
        meter.setThreadAllocatedMemoryEnabled(true);
        builder.finish();
        builder.finishForScoring();
        long before = meter.getCurrentThreadAllocatedBytes();
        var full = builder.finish();
        long middle = meter.getCurrentThreadAllocatedBytes();
        var scoring = builder.finishForScoring();
        long after = meter.getCurrentThreadAllocatedBytes();
        System.out.printf("Full split: %d rows, %d bytes%n", full.training().size(), middle - before);
        System.out.printf("Scoring: %d rows, %d bytes%n", scoring.training().size(), after - middle);
    }
}
