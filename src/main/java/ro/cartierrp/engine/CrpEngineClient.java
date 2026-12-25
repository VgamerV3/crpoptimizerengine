package ro.cartierrp.engine;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ro.cartierrp.engine.compat.DynamicFpsCompat;
import ro.cartierrp.engine.config.EngineConfig;
import ro.cartierrp.engine.net.AttestationHook;
import ro.cartierrp.engine.net.PackReloadKeepalive;
import ro.cartierrp.engine.pack.PackReaderRegistry;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;
import ro.cartierrp.engine.shader.AdaptiveShaderCompiler;

/**
 * Clean-room Fabric 26.3 entrypoint for {@code ro.cartierrp.engine}.
 * Zero bundled Cartier RP pack assets; zero PackForge code.
 */
public final class CrpEngineClient implements ClientModInitializer {
    public static final String MOD_ID = "crpoptimizerengine";
    public static final Logger LOGGER = LoggerFactory.getLogger("CRPOptimizerEngine");

    private static volatile EngineConfig config;

    @Override
    public void onInitializeClient() {
        Minecraft mc = Minecraft.getInstance();
        var gameDir = mc != null && mc.gameDirectory != null
                ? mc.gameDirectory.toPath()
                : java.nio.file.Path.of(".");
        EngineConfig cfg = EngineConfig.load(gameDir);
        config = cfg;

        PackReaderRegistry.init(cfg.packCacheDir(), cfg.sliceCacheMaxBytes());
        AdaptiveShaderCompiler.init(cfg);
        RuntimeOptimizer.init(cfg);
        PackReloadKeepalive.start(cfg.keepaliveIntervalMs());
        AttestationHook.register(cfg);
        EngineConfig.registerStreamerModeListener(enabled -> {
            RuntimeOptimizer.setStreamerModeActive(enabled);
            DynamicFpsCompat.apply(enabled);
        });
        DynamicFpsCompat.apply(cfg.streamerMode());

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            RuntimeOptimizer.nextFrame();
            DynamicFpsCompat.ensureSuppressedIfEnabled();
        });

        LOGGER.info(
                "CRP Optimizer Engine initialized (mobileLowRam={}, maxAtlasSize={}, workers={}, budgetMiB={}, streamerMode={})",
                cfg.mobileLowRamMode(),
                cfg.maxAtlasSize(),
                cfg.workerThreads(),
                cfg.atlasMemoryBudgetMiB(),
                cfg.streamerMode());
    }

    public static EngineConfig config() {
        return config;
    }
}
