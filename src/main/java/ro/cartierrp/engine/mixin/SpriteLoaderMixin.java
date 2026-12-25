package ro.cartierrp.engine.mixin;

import java.util.concurrent.Executor;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.CrpEngineClient;
import ro.cartierrp.engine.atlas.StreamingAtlasStitcher;

@Mixin(SpriteLoader.class)
public abstract class SpriteLoaderMixin {
    @Shadow
    @Final
    @Mutable
    private int maxSupportedTextureSize;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void crpengine$applyAtlasCap(Identifier location, int maxSize, CallbackInfo ci) {
        this.maxSupportedTextureSize = StreamingAtlasStitcher.effectiveMaxAtlasSize(
                this.maxSupportedTextureSize, CrpEngineClient.config());
    }

    @ModifyVariable(method = "loadAndStitch", at = @At("HEAD"), argsOnly = true)
    private Executor crpengine$capWorkerExecutor(Executor executor) {
        return StreamingAtlasStitcher.wrapBoundedExecutor(executor, CrpEngineClient.config());
    }
}
