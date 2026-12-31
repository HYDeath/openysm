package com.elfmcys.yesstevemodel.client.perf;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.sun.management.ThreadMXBean;
import rip.ysm.render.YsmBufferSource;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

/**
 * One line every 60 seconds so a frame-time drop can be attributed
 * without an on/off test. All clocks are render-thread only.
 */
public final class YsmPerf {
    private static final long WINDOW_NS = 60_000_000_000L;
    private static final int GAP_CAP = 32768;

    private static final ThreadMXBean ALLOC = threadAlloc();

    private static boolean enabled = true;
    private static long windowStart;
    private static int frames;
    private static long tickNs;
    private static long waitNs;
    private static long playerNs;
    private static long skinNs;
    private static long replayNs;
    private static long hookNs;
    private static long vertices;
    private static int asyncSamples;
    private static int asyncMisses;
    private static int hookEntities;
    private static long poses;
    private static long posesReused;
    private static long bonesRebuilt;
    private static long bonesTotal;
    private static long lastGcCount = -1L;
    private static long lastGcTime = -1L;
    private static long lastAlloc = -1L;
    private static long allocBytes;
    private static long playerBytes;
    private static long replayBytes;
    private static long lastFrameNs;
    private static long[] gaps = new long[256];
    private static int gapCount;
    private static long gapMax;

    private YsmPerf() {
    }

    public static void frame() {
        enabled = readEnabled();
        YsmBufferSource.recycleFrame();
        if (!enabled) {
            return;
        }
        long now = System.nanoTime();
        if (lastFrameNs != 0L) {
            long gap = now - lastFrameNs;
            if (gapCount < GAP_CAP) {
                if (gapCount == gaps.length) {
                    gaps = Arrays.copyOf(gaps, Math.min(gaps.length * 2, GAP_CAP));
                }
                if (gapCount < gaps.length) {
                    gaps[gapCount++] = gap;
                }
            }
            if (gap > gapMax) {
                gapMax = gap;
            }
        }
        lastFrameNs = now;
        long bytes = allocated();
        if (bytes >= 0L) {
            if (lastAlloc >= 0L && bytes >= lastAlloc) {
                allocBytes += bytes - lastAlloc;
            }
            lastAlloc = bytes;
        }
        if (windowStart == 0L) {
            windowStart = now;
            lastGcCount = gcCount();
            lastGcTime = gcTime();
        }
        frames++;
        if (now - windowStart < WINDOW_NS) {
            return;
        }
        flush(now);
    }

    public static long start() {
        return enabled ? System.nanoTime() : 0L;
    }

    public static long elapsed(long started) {
        return started == 0L ? 0L : System.nanoTime() - started;
    }

    public static long allocated() {
        if (ALLOC == null) {
            return -1L;
        }
        try {
            return ALLOC.getCurrentThreadAllocatedBytes();
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    public static void addTick(long nanos) {
        if (enabled) {
            tickNs += nanos;
        }
    }

    public static void addWait(long nanos) {
        if (enabled) {
            waitNs += nanos;
        }
    }

    public static void addPlayer(long nanos) {
        if (enabled) {
            playerNs += nanos;
        }
    }

    public static void addPlayerBytes(long bytes) {
        if (enabled && bytes > 0L) {
            playerBytes += bytes;
        }
    }

    public static void addSkin(long nanos, int vertexCount) {
        if (enabled) {
            skinNs += nanos;
            vertices += vertexCount;
        }
    }

    public static void addReplay(long nanos, int vertexCount) {
        if (enabled) {
            replayNs += nanos;
        }
    }

    public static void addReplayBytes(long bytes) {
        if (enabled && bytes > 0L) {
            replayBytes += bytes;
        }
    }

    public static void addHook(long nanos) {
        if (enabled) {
            hookNs += nanos;
            hookEntities++;
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** One model pose taken from its cache: how many of its bones had to be rebuilt this frame. */
    public static void addPose(int rebuilt, int bones) {
        if (enabled) {
            poses++;
            if (rebuilt == 0) {
                posesReused++;
            }
            bonesRebuilt += rebuilt;
            bonesTotal += bones;
        }
    }

    public static void asyncSample(boolean missed) {
        if (!enabled) {
            return;
        }
        asyncSamples++;
        if (missed) {
            asyncMisses++;
        }
    }

    private static void flush(long now) {
        double seconds = (now - windowStart) / 1_000_000_000.0d;
        int counted = Math.max(frames, 1);
        long gc = gcCount();
        long gcMs = gcTime();
        long gcDelta = lastGcCount < 0L ? 0L : gc - lastGcCount;
        long gcMsDelta = lastGcTime < 0L ? 0L : gcMs - lastGcTime;
        FrameStats stats = frameStats();
        YesSteveModel.LOGGER.info(
                "[YSM] perf fps={} skin={}ms replay={}ms player={}ms tick={}ms wait={}ms hook={}ms verts={} asyncMiss={}/{} hookEntities={} gc=+{} gcMs=+{} frameAvg={}ms frameMax={}ms frameP99={}ms spikes={} allocMB={} playerMB={} replayMB={} poses={} poseReuse={}% bonesRebuilt={}%",
                Math.round(counted / seconds),
                millisPerFrame(skinNs, counted),
                millisPerFrame(replayNs, counted),
                millisPerFrame(playerNs, counted),
                millisPerFrame(tickNs, counted),
                millisPerFrame(waitNs, counted),
                millisPerFrame(hookNs, counted),
                vertices / counted,
                asyncMisses,
                asyncSamples,
                hookEntities,
                gcDelta,
                gcMsDelta,
                stats.avg,
                stats.max,
                stats.p99,
                stats.spikes,
                megabytesPerSecond(allocBytes, seconds),
                megabytesPerSecond(playerBytes, seconds),
                megabytesPerSecond(replayBytes, seconds),
                String.format(Locale.ROOT, "%.1f", poses / (double) counted),
                poses == 0L ? 0L : posesReused * 100L / poses,
                bonesTotal == 0L ? 0L : bonesRebuilt * 100L / bonesTotal
        );
        windowStart = now;
        frames = 0;
        tickNs = 0L;
        waitNs = 0L;
        playerNs = 0L;
        skinNs = 0L;
        replayNs = 0L;
        hookNs = 0L;
        vertices = 0L;
        asyncSamples = 0;
        asyncMisses = 0;
        hookEntities = 0;
        poses = 0L;
        posesReused = 0L;
        bonesRebuilt = 0L;
        bonesTotal = 0L;
        allocBytes = 0L;
        playerBytes = 0L;
        replayBytes = 0L;
        gapCount = 0;
        gapMax = 0L;
        lastGcCount = gc;
        lastGcTime = gcMs;
    }

    private static FrameStats frameStats() {
        if (gapCount <= 0) {
            return new FrameStats("0.00", "0.00", "0.00", 0);
        }
        long sum = 0L;
        for (int i = 0; i < gapCount; i++) {
            sum += gaps[i];
        }
        double avg = sum / (double) gapCount;
        int spikes = 0;
        for (int i = 0; i < gapCount; i++) {
            if (gaps[i] > avg * 2.0d) {
                spikes++;
            }
        }
        long[] sorted = Arrays.copyOf(gaps, gapCount);
        Arrays.sort(sorted);
        int index = (int) Math.ceil(gapCount * 0.99d) - 1;
        if (index < 0) {
            index = 0;
        }
        if (index >= gapCount) {
            index = gapCount - 1;
        }
        long max = Math.max(gapMax, sorted[gapCount - 1]);
        return new FrameStats(millis(avg), millis(max), millis(sorted[index]), spikes);
    }

    private static String millisPerFrame(long nanos, int counted) {
        return String.format(Locale.ROOT, "%.3f", (nanos / (double) counted) / 1_000_000.0d);
    }

    private static String millis(double nanos) {
        return String.format(Locale.ROOT, "%.2f", nanos / 1_000_000.0d);
    }

    private static String megabytesPerSecond(long bytes, double seconds) {
        if (ALLOC == null || seconds <= 0.0d) {
            return "na";
        }
        return String.format(Locale.ROOT, "%.1f", (bytes / seconds) / (1024.0d * 1024.0d));
    }

    private static boolean readEnabled() {
        if (GeneralConfig.PERF_LOG == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(GeneralConfig.PERF_LOG.get());
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static long gcCount() {
        long total = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long count = bean.getCollectionCount();
            if (count > 0L) {
                total += count;
            }
        }
        return total;
    }

    private static long gcTime() {
        long total = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long time = bean.getCollectionTime();
            if (time > 0L) {
                total += time;
            }
        }
        return total;
    }

    private static ThreadMXBean threadAlloc() {
        if (ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()) {
            try {
                bean.setThreadAllocatedMemoryEnabled(true);
                return bean;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private record FrameStats(String avg, String max, String p99, int spikes) {
    }
}
