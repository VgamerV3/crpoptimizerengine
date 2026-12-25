package ro.cartierrp.engine.mixin;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.CrpEngineClient;
import ro.cartierrp.engine.compat.DynamicFpsCompat;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

/**
 * Adds a compact Streamer Mode toggle button to the top-right corner of the ESC pause menu.
 */
@Mixin(PauseScreen.class)
public abstract class PauseScreenMixin extends Screen {
    @Shadow private boolean showPauseMenu;

    protected PauseScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "createPauseMenu", at = @At("TAIL"))
    private void crpengine$addStreamerModeToggle(CallbackInfo ci) {
        if (!this.showPauseMenu) {
            return;
        }
        int buttonWidth = 128;
        int buttonHeight = 20;
        int x = Math.max(8, this.width - buttonWidth - 8);
        int y = 8;

        Button toggle = Button.builder(
                crpengine$streamerModeLabel(RuntimeOptimizer.isStreamerModeActive()),
                button -> {
                    boolean next = !RuntimeOptimizer.isStreamerModeActive();
                    if (CrpEngineClient.config() != null) {
                        CrpEngineClient.config().setStreamerMode(next);
                    }
                    RuntimeOptimizer.setStreamerModeActive(next);
                    DynamicFpsCompat.apply(next);
                    button.setMessage(crpengine$streamerModeLabel(next));
                }
        )
                .bounds(x, y, buttonWidth, buttonHeight)
                .tooltip(Tooltip.create(Component.literal(
                        "Keeps rendering, prevents Alt+Tab auto-pause, and disables background FPS limiting."
                )))
                .build();

        this.addRenderableWidget(toggle);
    }

    @Unique
    private static Component crpengine$streamerModeLabel(boolean enabled) {
        Component state = enabled
                ? Component.literal("ON").withStyle(ChatFormatting.GREEN)
                : Component.literal("OFF").withStyle(ChatFormatting.GRAY);
        return Component.literal("Streamer Mode: ").append(state);
    }
}
