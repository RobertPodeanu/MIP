package gamebench;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/**
 * Records the start time and work time of every frame into preallocated arrays,
 * so measuring does not allocate anything during the run.
 */
final class FrameRecorder {
    static final double INTERVAL_TOLERANCE_MS = 1.0;

    private final long[] startNs;
    private final long[] workNs;
    private int count;

    FrameRecorder(int capacity) {
        startNs = new long[capacity];
        workNs = new long[capacity];
    }

    boolean hasRoom() { return count < startNs.length; }

    void record(long start, long work) {
        startNs[count] = start;
        workNs[count] = work;
        count++;
    }

    int count() { return count; }

    /**
     * Columns: frame, uptime_ms (same clock as -Xlog "uptime", for matching GC pauses to frames),
     * work_ms (update + render), interval_ms (start of this frame minus start of the previous one).
     */
    void writeCsv(Path file, long uptimeOffsetNs) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(file))) {
            out.println("frame,uptime_ms,work_ms,interval_ms");
            for (int i = 0; i < count; i++) {
                String interval = i == 0 ? "" : fmt((startNs[i] - startNs[i - 1]) / 1e6);
                out.println(i + "," + fmt((startNs[i] + uptimeOffsetNs) / 1e6) + ","
                        + fmt(workNs[i] / 1e6) + "," + interval);
            }
        }
    }

    /** Prints the article's metrics for frames after the warm-up period. */
    void printSummary(double warmupSeconds, double budgetMs) {
        int from = 0;
        while (from < count && (startNs[from] - startNs[0]) / 1e9 < warmupSeconds) from++;
        int n = count - from;
        if (n < 2) {
            System.out.println("Not enough frames after warm-up for a summary.");
            return;
        }
        double[] work = new double[n];
        double[] interval = new double[n];
        for (int i = 0; i < n; i++) {
            int f = from + i;
            work[i] = workNs[f] / 1e6;
            interval[i] = f == 0 ? work[i] : (startNs[f] - startNs[f - 1]) / 1e6;
        }
        System.out.printf(Locale.ROOT, "Frames analysed: %d (after %.0f s warm-up)%n", n, warmupSeconds);
        print("work time", work, budgetMs);
        // Paced intervals sit at exactly the budget, so a "missed" frame needs a tolerance.
        print("interval ", interval, budgetMs + INTERVAL_TOLERANCE_MS);
    }

    private static void print(String label, double[] ms, double budgetMs) {
        Stats s = Stats.of(ms, budgetMs);
        System.out.printf(Locale.ROOT,
                "%s: mean %.3f ms | p50 %.3f | p99 %.3f | p99.9 %.3f | max %.3f | avg FPS %.1f | 1%% low FPS %.1f | over budget %d%n",
                label, s.mean, s.p50, s.p99, s.p999, s.max, s.avgFps, s.low1Fps, s.overBudget);
    }

    /** Metric definitions from the article (Section "Metrici"). */
    record Stats(double mean, double p50, double p99, double p999, double max,
                 double avgFps, double low1Fps, int overBudget) {
        static Stats of(double[] ms, double budgetMs) {
            double[] desc = ms.clone();
            Arrays.sort(desc);
            reverse(desc);
            int n = desc.length;
            double sum = 0;
            int over = 0;
            for (double v : desc) { sum += v; if (v > budgetMs) over++; }
            int k = (int) Math.ceil(0.01 * n);
            double worst = 0;
            for (int i = 0; i < k; i++) worst += desc[i];
            return new Stats(sum / n, percentile(desc, 0.50), percentile(desc, 0.99), percentile(desc, 0.999),
                    desc[0], 1000.0 * n / sum, 1000.0 * k / worst, over);
        }

        /** p_q = t_(ceil((1-q) n)) on the descending order, i.e. the ceil((1-q) n)-th slowest frame. */
        static double percentile(double[] desc, double q) {
            int rank = Math.max(1, (int) Math.ceil((1 - q) * desc.length));
            return desc[rank - 1];
        }

        private static void reverse(double[] a) {
            for (int i = 0, j = a.length - 1; i < j; i++, j--) { double t = a[i]; a[i] = a[j]; a[j] = t; }
        }
    }

    private static String fmt(double v) { return String.format(Locale.ROOT, "%.4f", v); }
}
