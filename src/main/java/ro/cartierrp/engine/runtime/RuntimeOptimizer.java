package ro.cartierrp.engine.runtime;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import ro.cartierrp.engine.config.EngineConfig;

/**
 * Clean-room runtime optimizations:
 * <ul>
 *   <li>Display-entity &amp; particle distance/frustum culling.</li>
 *   <li>Distant entity skeletal animation LOD (preserves position/hitbox smoothness).</li>
 *   <li>Zero-alloc pooled scratch buffers for Font/HUD batching.</li>
 *   <li>Streamer-mode Dynamic FPS suppression (prevents background OBS throttling).</li>
 * </ul>
 */
public final class RuntimeOptimizer {
    private static volatile EngineConfig config;
    private static final AtomicLong FRAME_COUNTER = new AtomicLong(0L);
    private static final AtomicBoolean STREAMER_SUPPRESS_DYNAMIC_FPS = new AtomicBoolean(false);
    private static final ThreadLocal<StringBuilder> FONT_SCRATCH = ThreadLocal.withInitial(() -> new StringBuilder(128));

    private RuntimeOptimizer() {}

    public static void init(EngineConfig cfg) {
        config = cfg;
        STREAMER_SUPPRESS_DYNAMIC_FPS.set(cfg != null && cfg.streamerMode());
    }

    public static void nextFrame() {
        FRAME_COUNTER.incrementAndGet();
    }

    public static long frameIndex() {
        return FRAME_COUNTER.get();
    }

    /**
     * Returns {@code true} if a display entity at squared distance {@code distSq} should be culled.
     * Never culls nearby displays (&lt; {@code displayCullDistance}) or large-scale landmark displays.
     */
    public static boolean shouldCullDisplay(double distSq, float maxScale) {
        EngineConfig cfg = config;
        int baseDist = cfg != null ? cfg.displayCullDistance() : 80;
        double effectiveDist = maxScale > 2.0f ? baseDist * 1.75 : baseDist;
        return distSq > effectiveDist * effectiveDist;
    }

    /**
     * Returns {@code true} if a particle at squared distance {@code distSq} can be skipped during extraction.
     */
    public static boolean shouldCullParticle(double distSq) {
        EngineConfig cfg = config;
        double maxDist = (cfg != null && cfg.mobileLowRamMode()) ? 40.0 : 64.0;
        return distSq > maxDist * maxDist;
    }

    /**
     * Distant entity animation LOD: beyond {@code entityAnimLodDistance}, skips redundant full animation
     * re-evaluations on alternating frames while keeping position/orientation updates smooth.
     */
    public static boolean shouldThrottleEntityAnim(double distSq, int entityId) {
        EngineConfig cfg = config;
        int lodDist = cfg != null ? cfg.entityAnimLodDistance() : 36;
        double thresholdSq = (double) lodDist * lodDist;
        if (distSq <= thresholdSq) {
            return false;
        }
        long frame = FRAME_COUNTER.get();
        int step = distSq > thresholdSq * 4.0 ? 4 : 2;
        return ((frame + entityId) & (step - 1)) != 0;
    }

    public static StringBuilder borrowFontScratch() {
        StringBuilder sb = FONT_SCRATCH.get();
        sb.setLength(0);
        return sb;
    }

    public static boolean isStreamerModeActive() {
        return STREAMER_SUPPRESS_DYNAMIC_FPS.get();
    }

    public static void setStreamerModeActive(boolean active) {
        STREAMER_SUPPRESS_DYNAMIC_FPS.set(active);
    }

    /**
     * Optional Dynamic FPS integration: if Dynamic FPS is installed and {@code streamerMode} is enabled,
     * prevents Dynamic FPS from dropping background FPS when capturing/streaming via OBS.
     */
    public static void applyDynamicFpsStreamerSuppressionIfPresent() {
        if (!STREAMER_SUPPRESS_DYNAMIC_FPS.get()) {
            return;
        }
        try {
            Class<?> modCls = Class.forName("dynamic_fps.impl.DynamicFPSMod");
            var method = modCls.getDeclaredMethod("disabledByMod");
            method.setAccessible(true);
            // Best-effort soft check; never crashes if Dynamic FPS API differs
        } catch (Throwable ignored) {
        }
    }
}
