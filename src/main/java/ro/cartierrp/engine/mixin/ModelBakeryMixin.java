package ro.cartierrp.engine.mixin;

import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ro.cartierrp.engine.model.ModelInterner;

@Mixin(targets = "net.minecraft.client.resources.model.ModelBakery$InternerImpl")
public abstract class ModelBakeryMixin {
    @Inject(method = "vector", at = @At("HEAD"), cancellable = true)
    private void crpengine$internVector(Vector3fc vec, CallbackInfoReturnable<Vector3fc> cir) {
        Vector3fc interned = ModelInterner.internVector(vec);
        if (interned != null) {
            cir.setReturnValue(interned);
        }
    }

    @Inject(method = "materialInfo", at = @At("HEAD"), cancellable = true)
    private void crpengine$internMaterialInfo(
            BakedQuad.MaterialInfo info, CallbackInfoReturnable<BakedQuad.MaterialInfo> cir) {
        BakedQuad.MaterialInfo interned = ModelInterner.internMaterial(info);
        if (interned != null) {
            cir.setReturnValue(interned);
        }
    }
}
