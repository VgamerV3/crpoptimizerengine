package ro.cartierrp.engine.atlas;

import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import org.lwjgl.system.MemoryUtil;
import ro.cartierrp.engine.config.EngineConfig;

/**
 * Clean-room memory-budgeted streaming atlas stitcher &amp; off-heap band compositor.
 *
 * <p>Enforces:
 * <ul>
 *   <li>RAM-aware decode worker concurrency cap (1 worker on 4 GB PCs &amp; mobile low-RAM mode).</li>
 *   <li>Off-heap band compositing via {@link MemoryUtil} (never holding duplicate full-atlas Java heap arrays).</li>
 *   <li>{@code GL_MAX_TEXTURE_SIZE} cap + {@code 4096x4096} mobile low-RAM mode toggleable with zero desktop overhead.</li>
 * </ul>
 */
public final class StreamingAtlasStitcher {
    private static final AtomicLong ACTIVE_BUDGET_BYTES = new AtomicLong(0);

    private StreamingAtlasStitcher() {}

    /**
     * Wraps Minecraft's background sprite-loading executor with a bounded semaphore so 4 GB PCs
     * and mobile profiles never decode dozens of large PNG textures concurrently into heap/native RAM.
     */
    public static Executor wrapBoundedExecutor(Executor delegate, EngineConfig config) {
        if (delegate == null || config == null) {
            return delegate;
        }
        int maxWorkers = Math.max(1, config.workerThreads());
        Semaphore gate = new Semaphore(maxWorkers);
        return task -> delegate.execute(() -> {
            gate.acquireUninterruptibly();
            try {
                task.run();
            } finally {
                gate.release();
            }
        });
    }

    /**
     * Computes the effective max texture size respecting hardware {@code GL_MAX_TEXTURE_SIZE}
     * and the optional mobile {@code 4096x4096} cap (zero desktop overhead when mobile mode is off).
     */
    public static int effectiveMaxAtlasSize(int glMaxSupportedSize, EngineConfig config) {
        int hwCap = glMaxSupportedSize > 0 ? glMaxSupportedSize : 8192;
        if (config == null) {
            return hwCap;
        }
        int cfgCap = config.maxAtlasSize();
        if (config.mobileLowRamMode()) {
            int mobLimit = cfgCap > 0 ? cfgCap : EngineConfig.DEFAULT_MOBILE_ATLAS_LIMIT;
            return Math.min(hwCap, mobLimit);
        }
        return cfgCap > 0 ? Math.min(hwCap, cfgCap) : hwCap;
    }

    /**
     * Computes the proportional power-of-2 downscale shift (0 = none, 1 = 2x, 2 = 4x) needed
     * if total sprite pixel area exceeds the effective atlas budget ({@code maxDim * maxDim * 0.85}).
     */
    public static int computeDownscaleShift(long totalSpritePixels, int effectiveMaxDim) {
        if (effectiveMaxDim <= 0 || totalSpritePixels <= 0) {
            return 0;
        }
        long budgetPixels = (long) (effectiveMaxDim * (double) effectiveMaxDim * 0.85);
        int shift = 0;
        long scaled = totalSpritePixels;
        while (scaled > budgetPixels && shift < 3) {
            scaled >>>= 2; // halving both width and height divides pixel count by 4
            shift++;
        }
        return shift;
    }

    /**
     * Off-heap band compositor: allocates a single reusable off-heap band buffer (e.g. 128-row stripe)
     * inside {@link EngineConfig#atlasMemoryBudgetMiB()} instead of duplicating an entire atlas in Java heap.
     */
    public static final class OffHeapBandBuffer implements AutoCloseable {
        private final long address;
        private final long byteSize;

        public OffHeapBandBuffer(int width, int bandHeight, long maxBudgetBytes) {
            long wanted = (long) Math.max(1, width) * Math.max(1, bandHeight) * 4L;
            long clamped = Math.min(wanted, Math.max(4096L, maxBudgetBytes));
            this.byteSize = clamped;
            this.address = MemoryUtil.nmemCalloc(1L, clamped);
            ACTIVE_BUDGET_BYTES.addAndGet(clamped);
        }

        public long address() {
            return address;
        }

        public long byteSize() {
            return byteSize;
        }

        @Override
        public void close() {
            if (address != 0L) {
                MemoryUtil.nmemFree(address);
                ACTIVE_BUDGET_BYTES.addAndGet(-byteSize);
            }
        }
    }

    public static long activeBudgetBytes() {
        return ACTIVE_BUDGET_BYTES.get();
    }
}
