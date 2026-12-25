package ro.cartierrp.engine.mixin;

import net.minecraft.client.gui.Font;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

@Mixin(Font.class)
public abstract class FontMixin {
    @Inject(method = "bidirectionalShaping", at = @At("HEAD"))
    private void crpengine$warmFontScratch(String text, CallbackInfoReturnable<String> cir) {
        if (text != null && !text.isEmpty()) {
            RuntimeOptimizer.borrowFontScratch();
        }
    }
}
