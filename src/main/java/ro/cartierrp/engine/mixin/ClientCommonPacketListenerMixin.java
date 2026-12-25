package ro.cartierrp.engine.mixin;

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.net.PackReloadKeepalive;

@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientCommonPacketListenerMixin {
    @Shadow
    @Final
    protected Connection connection;

    @Inject(method = "handleKeepAlive", at = @At("HEAD"), cancellable = true)
    private void crpengine$keepAliveDuringPackReload(ClientboundKeepAlivePacket packet, CallbackInfo ci) {
        if (PackReloadKeepalive.handleKeepAliveImmediate(this.connection, packet.getId())) {
            ci.cancel();
        }
    }

    @Inject(method = "handleResourcePackPush", at = @At("HEAD"))
    private void crpengine$onPackPush(ClientboundResourcePackPushPacket packet, CallbackInfo ci) {
        PackReloadKeepalive.trackConnection(this.connection);
        PackReloadKeepalive.setReloadActive(true);
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void crpengine$onDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        PackReloadKeepalive.untrackConnection(this.connection);
        PackReloadKeepalive.setReloadActive(false);
    }
}
