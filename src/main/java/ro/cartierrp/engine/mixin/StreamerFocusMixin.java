package ro.cartierrp.engine.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

/**
 * Prevents automatic {@code PauseScreen} opening on window focus loss when Streamer Mode is enabled.
 * Manual ESC presses remain unaffected.
 */
@Mixin(Minecraft.class)
public abstract class StreamerFocusMixin {
    @Shadow private long lastActiveTime;

    @Inject(method = "pauseIfInactive", at = @At("HEAD"), cancellable = true)
    private void crpengine$skipFocusLossAutoPause(CallbackInfo ci) {
        if (RuntimeOptimizer.isStreamerModeActive()) {
            this.lastActiveTime = Util.getMillis();
            ci.cancel();
        }
    }
}
