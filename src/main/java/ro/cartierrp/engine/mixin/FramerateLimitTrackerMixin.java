package ro.cartierrp.engine.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

/**
 * Disables vanilla inactivity/iconified/AFK framerate throttling when Streamer Mode is enabled.
 * Priority 1100 runs outer to Dynamic FPS's injection on {@code getFramerateLimit()}.
 */
@Mixin(value = FramerateLimitTracker.class, priority = 1100)
public abstract class FramerateLimitTrackerMixin {
    @Shadow private int framerateLimit;

    @Inject(method = "getFramerateLimit", at = @At("HEAD"), cancellable = true)
    private void crpengine$uncapFramerateLimit(CallbackInfoReturnable<Integer> cir) {
        if (RuntimeOptimizer.isStreamerModeActive()) {
            cir.setReturnValue(this.framerateLimit);
        }
    }

    @Inject(method = "getThrottleReason", at = @At("HEAD"), cancellable = true)
    private void crpengine$clearThrottleReason(
            CallbackInfoReturnable<FramerateLimitTracker.FramerateThrottleReason> cir
    ) {
        if (RuntimeOptimizer.isStreamerModeActive()) {
            cir.setReturnValue(FramerateLimitTracker.FramerateThrottleReason.NONE);
        }
    }

    @Inject(method = "isHeavilyThrottled", at = @At("HEAD"), cancellable = true)
    private void crpengine$clearHeavyThrottle(CallbackInfoReturnable<Boolean> cir) {
        if (RuntimeOptimizer.isStreamerModeActive()) {
            cir.setReturnValue(Boolean.FALSE);
        }
    }
}
