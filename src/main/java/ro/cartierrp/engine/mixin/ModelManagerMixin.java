package ro.cartierrp.engine.mixin;

import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.model.ModelInterner;
import ro.cartierrp.engine.net.PackReloadKeepalive;

@Mixin(ModelManager.class)
public abstract class ModelManagerMixin {
    @Inject(method = "apply", at = @At("TAIL"))
    private void crpengine$onReloadApplied(CallbackInfo ci) {
        ModelInterner.clearTransientTables();
        PackReloadKeepalive.setReloadActive(false);
    }
}
