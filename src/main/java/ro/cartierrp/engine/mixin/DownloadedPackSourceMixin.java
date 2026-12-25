package ro.cartierrp.engine.mixin;

import net.minecraft.client.resources.server.DownloadedPackSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.net.PackReloadKeepalive;

@Mixin(DownloadedPackSource.class)
public abstract class DownloadedPackSourceMixin {
    @Inject(method = "startReload", at = @At("HEAD"))
    private void crpengine$onStartReload(CallbackInfo ci) {
        PackReloadKeepalive.setReloadActive(true);
    }

    @Inject(method = "onReloadSuccess", at = @At("TAIL"))
    private void crpengine$onReloadSuccess(CallbackInfo ci) {
        PackReloadKeepalive.setReloadActive(false);
    }

    @Inject(method = "onRecoveryFailure", at = @At("TAIL"))
    private void crpengine$onRecoveryFailure(CallbackInfo ci) {
        PackReloadKeepalive.setReloadActive(false);
    }
}
