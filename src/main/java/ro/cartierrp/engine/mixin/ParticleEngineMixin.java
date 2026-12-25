package ro.cartierrp.engine.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void crpengine$cullDistantParticles(Particle particle, CallbackInfo ci) {
        if (particle == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.gameRenderer == null || mc.gameRenderer.mainCamera() == null) {
            return;
        }
        var camPos = mc.gameRenderer.mainCamera().position();
        var box = particle.getBoundingBox();
        double px = (box.minX + box.maxX) * 0.5;
        double py = (box.minY + box.maxY) * 0.5;
        double pz = (box.minZ + box.maxZ) * 0.5;
        double dx = px - camPos.x;
        double dy = py - camPos.y;
        double dz = pz - camPos.z;
        if (RuntimeOptimizer.shouldCullParticle(dx * dx + dy * dy + dz * dz)) {
            particle.remove();
            ci.cancel();
        }
    }
}
