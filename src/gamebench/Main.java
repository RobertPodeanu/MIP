package gamebench;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Runs the game loop for a fixed time and records every frame.
 *
 * <pre>
 * java -Xms2g -Xmx2g -XX:+UseZGC -cp out/classes gamebench.Main --mode naive --entities 4000 --duration 60
 * </pre>
 */
public final class Main {

    static final class Config {
        String mode = "naive";
        int entities = 4_000;
        double duration = 60;
        int fps = 60;
        double warmup = 10;
        int worldMb = 512;
        double streamRate = 60;
        long seed = 42;
        boolean render = false;
        String out = "frames.csv";

        static Config parse(String[] args) {
            Config c = new Config();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "--mode" -> c.mode = args[++i];
                    case "--entities" -> c.entities = Integer.parseInt(args[++i]);
                    case "--duration" -> c.duration = Double.parseDouble(args[++i]);
                    case "--fps" -> c.fps = Integer.parseInt(args[++i]);
                    case "--warmup" -> c.warmup = Double.parseDouble(args[++i]);
                    case "--world-mb" -> c.worldMb = Integer.parseInt(args[++i]);
                    case "--stream-rate" -> c.streamRate = Double.parseDouble(args[++i]);
                    case "--seed" -> c.seed = Long.parseLong(args[++i]);
                    case "--render" -> c.render = true;
                    case "--out" -> c.out = args[++i];
                    case "--help", "-h" -> { usage(); System.exit(0); }
                    default -> { System.err.println("Unknown option: " + a); usage(); System.exit(2); }
                }
            }
            if (!c.mode.equals("naive") && !c.mode.equals("pooled")) {
                System.err.println("--mode must be naive or pooled");
                System.exit(2);
            }
            return c;
        }

        static void usage() {
            System.out.println("""
                    Options:
                      --mode naive|pooled   allocation style (default naive)
                      --entities N          number of enemies (default 4000)
                      --duration S          seconds to run (default 60)
                      --fps N               frame cap, 0 = uncapped (default 60)
                      --warmup S            seconds excluded from the printed summary (default 10)
                      --world-mb N          long-lived level data in MiB (default 512)
                      --stream-rate N       level chunks replaced per second (default 60)
                      --seed N              random seed (default 42)
                      --render              open a window and draw the game
                      --out FILE            per-frame CSV output (default frames.csv)""");
        }
    }

    public static void main(String[] args) throws Exception {
        Config cfg = Config.parse(args);

        System.out.println("Java " + System.getProperty("java.vm.version") + " (" + System.getProperty("java.vm.name") + ")");
        System.out.print("GC:");
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) System.out.print(" [" + gc.getName() + "]");
        System.out.printf(Locale.ROOT, "%nHeap max: %d MiB, CPUs: %d%n",
                Runtime.getRuntime().maxMemory() >> 20, Runtime.getRuntime().availableProcessors());
        System.out.printf(Locale.ROOT, "mode=%s entities=%d duration=%.0fs fps=%d world=%dMiB stream=%.0f chunks/s%n",
                cfg.mode, cfg.entities, cfg.duration, cfg.fps, cfg.worldMb, cfg.streamRate);

        World world = cfg.mode.equals("pooled") ? new PooledWorld(cfg.entities, cfg.seed) : new NaiveWorld(cfg.entities, cfg.seed);
        ChunkStreamer streamer = new ChunkStreamer(cfg.worldMb, cfg.streamRate, cfg.seed);
        GameWindow window = cfg.render ? new GameWindow(1280, 720) : null;

        long perSecond = cfg.fps > 0 ? cfg.fps + 5 : 5_000;
        FrameRecorder recorder = new FrameRecorder((int) Math.min(20_000_000L, (long) (cfg.duration * perSecond) + 1_000));

        // Maps System.nanoTime() to JVM uptime, the clock used by -Xlog:gc*:...:uptime.
        long uptimeOffsetNs = ManagementFactory.getRuntimeMXBean().getUptime() * 1_000_000L - System.nanoTime();

        long frameNs = cfg.fps > 0 ? 1_000_000_000L / cfg.fps : 0;
        long begin = System.nanoTime();
        long end = begin + (long) (cfg.duration * 1e9);
        long deadline = begin;
        double lastFrameMs = 0;

        while (recorder.hasRoom()) {
            long start = System.nanoTime();
            if (start >= end) break;

            world.update(Params.DT);
            streamer.update(Params.DT);
            if (window != null) {
                if (!window.isOpen()) break;
                window.present(world, lastFrameMs);
            }

            long work = System.nanoTime() - start;
            recorder.record(start, work);
            lastFrameMs = work / 1e6;

            if (frameNs > 0) {
                deadline += frameNs;
                waitUntil(deadline);
                // If we fell more than a frame behind, do not try to "catch up" with a burst of frames.
                long now = System.nanoTime();
                if (now - deadline > frameNs) deadline = now;
            }
        }
        if (window != null) window.close();

        recorder.writeCsv(Path.of(cfg.out), uptimeOffsetNs);
        System.out.println("Frames recorded: " + recorder.count() + " -> " + cfg.out);
        recorder.printSummary(cfg.warmup, 1000.0 / 60);
        System.out.println("check: objects=" + world.objectCount() + " chunks=" + streamer.chunkCount()
                + " sum=" + streamer.checksum() + " hud=" + world.hud());
        System.exit(0);
    }

    /**
     * Busy-waits until the deadline, like a V-Sync wait. Sleeping (Thread.sleep / parkNanos) was
     * measured to overshoot by up to ~12 ms on Windows, which would add jitter that is not the GC's.
     * Costs one CPU core while waiting.
     */
    private static void waitUntil(long deadline) {
        while (deadline - System.nanoTime() > 0) Thread.onSpinWait();
    }
}
