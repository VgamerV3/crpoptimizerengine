package ro.cartierrp.engine.net;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import ro.cartierrp.engine.config.EngineConfig;

/**
 * Optional client attestation hook ({@code device_id} bonus trust signal only, never required for vanilla 26.3).
 * Only responds if the server explicitly sends a challenge on {@code cartier:engine_attest}.
 */
public final class AttestationHook {
    public static final Identifier CHANNEL_ID = Identifier.fromNamespaceAndPath("cartier", "engine_attest");
    private static final HexFormat HEX = HexFormat.of();

    public record AttestPayload(String token) implements CustomPacketPayload {
        public static final Type<AttestPayload> TYPE = new Type<>(CHANNEL_ID);
        public static final StreamCodec<RegistryFriendlyByteBuf, AttestPayload> CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeUtf(payload.token(), 256),
                        buf -> new AttestPayload(buf.readUtf(256)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private AttestationHook() {}

    public static void register(EngineConfig config) {
        if (config == null || !config.attestationEnabled()) {
            return;
        }
        try {
            PayloadTypeRegistry.clientboundPlay().register(AttestPayload.TYPE, AttestPayload.CODEC);
            PayloadTypeRegistry.serverboundPlay().register(AttestPayload.TYPE, AttestPayload.CODEC);
            ClientPlayNetworking.registerGlobalReceiver(AttestPayload.TYPE, (payload, context) -> {
                String response = buildAttestationToken(payload.token(), computeLocalDeviceId());
                context.client().execute(() -> {
                    if (ClientPlayNetworking.canSend(AttestPayload.TYPE)) {
                        ClientPlayNetworking.send(new AttestPayload(response));
                    }
                });
            });
        } catch (Throwable ignored) {
            // Safe no-op if networking already registered or in headless unit test
        }
    }

    public static String buildAttestationToken(String serverNonce, String deviceId) {
        String safeNonce = serverNonce == null ? "" : serverNonce.trim();
        String safeDevice = deviceId == null ? "unknown" : deviceId.trim();
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("crpengine-v1|".getBytes(StandardCharsets.UTF_8));
            md.update(safeNonce.getBytes(StandardCharsets.UTF_8));
            md.update((byte) '|');
            md.update(safeDevice.getBytes(StandardCharsets.UTF_8));
            return "crpe1:" + HEX.formatHex(md.digest()).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String computeLocalDeviceId() {
        String raw = System.getProperty("user.name", "") + "|"
                + System.getProperty("os.name", "") + "|"
                + System.getProperty("os.arch", "");
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(d).substring(0, 24);
        } catch (NoSuchAlgorithmException e) {
            return "default";
        }
    }
}
