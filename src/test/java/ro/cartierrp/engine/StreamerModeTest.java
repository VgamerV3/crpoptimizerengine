package ro.cartierrp.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ro.cartierrp.engine.compat.DynamicFpsCompat;
import ro.cartierrp.engine.config.EngineConfig;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

public final class StreamerModeTest {
    public static final class FakeDynamicFpsConfig {
        public static final FakeDynamicFpsConfig INSTANCE = new FakeDynamicFpsConfig();
        private boolean enabled = true;

        public boolean enabled() {
            return enabled;
        }

        public void setEnabled(boolean value) {
            this.enabled = value;
        }
    }

    public static final class FakeDynamicFpsMod {
        public static int statusChanges;
        public static boolean lastNotify;

        public static void onStatusChanged(boolean notify) {
            statusChanges++;
            lastNotify = notify;
        }
    }

    @AfterEach
    void cleanup() {
        EngineConfig.clearStreamerModeListenersForTest();
        RuntimeOptimizer.setStreamerModeActive(false);
        FakeDynamicFpsConfig.INSTANCE.setEnabled(true);
        FakeDynamicFpsMod.statusChanges = 0;
    }

    @Test
    void setStreamerModePersistsFlagAndNotifiesListeners(@TempDir Path tempDir) throws Exception {
        EngineConfig cfg = EngineConfig.load(tempDir);
        assertFalse(cfg.streamerMode());

        Path cfgFile = tempDir.resolve("config/crpoptimizerengine.json");
        assertTrue(Files.isRegularFile(cfgFile));

        List<Boolean> events = new ArrayList<>();
        EngineConfig.registerStreamerModeListener(events::add);

        cfg.setStreamerMode(true);
        assertTrue(cfg.streamerMode());
        assertEquals(List.of(true), events);

        var obj = JsonParser.parseString(Files.readString(cfgFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertTrue(obj.get("streamerMode").getAsBoolean());

        EngineConfig reloaded = EngineConfig.load(tempDir);
        assertTrue(reloaded.streamerMode());

        reloaded.setStreamerMode(false);
        assertFalse(reloaded.streamerMode());
        assertEquals(List.of(true, false), events);
    }

    @Test
    void legacyPackOptimizerConfigMigratesStreamerModeTrue(@TempDir Path tempDir) throws Exception {
        Path legacy = tempDir.resolve("config/crppackoptimizer.json");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "{\"configVersion\":15,\"streamerMode\":true}", StandardCharsets.UTF_8);

        EngineConfig cfg = EngineConfig.load(tempDir);
        assertTrue(cfg.streamerMode());
    }

    @Test
    void dynamicFpsCompatSuppressesAndRestoresSilently() throws Exception {
        String modCls = FakeDynamicFpsMod.class.getName();
        String cfgCls = FakeDynamicFpsConfig.class.getName();

        FakeDynamicFpsConfig.INSTANCE.setEnabled(true);
        FakeDynamicFpsMod.statusChanges = 0;

        var applyForTest = DynamicFpsCompat.class.getDeclaredMethod("applyForTest", String.class, String.class, boolean.class);
        applyForTest.setAccessible(true);
        applyForTest.invoke(null, modCls, cfgCls, true);
        assertFalse(FakeDynamicFpsConfig.INSTANCE.enabled());
        assertEquals(1, FakeDynamicFpsMod.statusChanges);
        assertTrue(FakeDynamicFpsMod.lastNotify);

        var applySame = DynamicFpsCompat.class.getDeclaredMethod("applySameTargetForTest", boolean.class);
        applySame.setAccessible(true);
        applySame.invoke(null, false);
        assertTrue(FakeDynamicFpsConfig.INSTANCE.enabled());
        assertEquals(2, FakeDynamicFpsMod.statusChanges);
    }
}
