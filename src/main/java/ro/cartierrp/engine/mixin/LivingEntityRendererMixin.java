package ro.cartierrp.engine.mixin;

import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin<
        T extends LivingEntity, S extends LivingEntityRenderState> {
    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
            at = @At("TAIL"))
    private void crpengine$distantEntityAnimLod(T entity, S state, float partialTick, CallbackInfo ci) {
        if (RuntimeOptimizer.shouldThrottleEntityAnim(state.distanceToCameraSq, entity.getId())) {
            // Quantize walk animation phase at distance so distant entities skip micro-jitter while keeping smooth movement
            state.walkAnimationPos = Math.round(state.walkAnimationPos * 4.0f) * 0.25f;
        }
    }
}
