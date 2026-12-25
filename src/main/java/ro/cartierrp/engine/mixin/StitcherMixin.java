package ro.cartierrp.engine.mixin;

import net.minecraft.client.renderer.texture.Stitcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.CrpEngineClient;
import ro.cartierrp.engine.atlas.StreamingAtlasStitcher;

@Mixin(Stitcher.class)
public abstract class StitcherMixin {
    @Shadow
    @Final
    @Mutable
    private int maxWidth;

    @Shadow
    @Final
    @Mutable
    private int maxHeight;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void crpengine$enforceAtlasLimit(int maxW, int maxH, int mipLevel, int padding, CallbackInfo ci) {
        int capW = StreamingAtlasStitcher.effectiveMaxAtlasSize(this.maxWidth, CrpEngineClient.config());
        int capH = StreamingAtlasStitcher.effectiveMaxAtlasSize(this.maxHeight, CrpEngineClient.config());
        if (capW > 0 && capW < this.maxWidth) {
            this.maxWidth = capW;
        }
        if (capH > 0 && capH < this.maxHeight) {
            this.maxHeight = capH;
        }
    }
}
