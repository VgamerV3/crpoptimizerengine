package ro.cartierrp.engine.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import ro.cartierrp.engine.CrpEngineClient;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;

/**
 * Suppresses Dynamic FPS background throttling and graphics-state downgrades
 * in-memory while Streamer Mode is enabled, without modifying {@code dynamic_fps.json}
 * and without triggering the top-center "Dynamic FPS Disabled" HUD banner.
 */
public final class DynamicFpsCompat {
    private static final String DEFAULT_MOD_CLASS = "dynamic_fps.impl.DynamicFPSMod";
    private static final String DEFAULT_CONFIG_CLASS = "dynamic_fps.impl.config.DynamicFPSConfig";

    private static volatile boolean initialized;
    private static volatile boolean available;
    private static volatile Object configInstance;
    private static volatile Method enabledMethod;
    private static volatile Method setEnabledMethod;
    private static volatile Method statusChangedMethod;

    private static volatile boolean suppressing;
    private static volatile boolean savedPreviousEnabled;

    private DynamicFpsCompat() {}

    public static synchronized void apply(boolean streamerModeEnabled) {
        ensureResolved(DEFAULT_MOD_CLASS, DEFAULT_CONFIG_CLASS);
        if (!available) {
            return;
        }
        applyResolved(streamerModeEnabled);
    }

    public static void ensureSuppressedIfEnabled() {
        if (!RuntimeOptimizer.isStreamerModeActive()) {
            return;
        }
        if (!initialized) {
            apply(true);
            return;
        }
        if (!available) {
            return;
        }
        try {
            if (Boolean.TRUE.equals(enabledMethod.invoke(configInstance))) {
                apply(true);
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
    }

    static synchronized void applyForTest(String modClassName, String configClassName, boolean streamerModeEnabled) {
        resetForTest();
        ensureResolved(modClassName, configClassName);
        if (available) {
            applyResolved(streamerModeEnabled);
        }
    }

    static synchronized void applySameTargetForTest(boolean streamerModeEnabled) {
        if (available) {
            applyResolved(streamerModeEnabled);
        }
    }

    static synchronized void resetForTest() {
        initialized = false;
        available = false;
        configInstance = null;
        enabledMethod = null;
        setEnabledMethod = null;
        statusChangedMethod = null;
        suppressing = false;
        savedPreviousEnabled = false;
    }

    static boolean isSuppressing() {
        return suppressing;
    }

    static boolean isAvailable() {
        return available;
    }

    private static void ensureResolved(String modClassName, String configClassName) {
        if (initialized) {
            return;
        }
        initialized = true;
        try {
            ClassLoader loader = DynamicFpsCompat.class.getClassLoader();
            Class<?> modClass = Class.forName(modClassName, false, loader);
            Class<?> cfgClass = Class.forName(configClassName, false, loader);
            Field instanceField = cfgClass.getField("INSTANCE");
            Object instance = instanceField.get(null);
            Method enabled = cfgClass.getMethod("enabled");
            Method setEnabled = cfgClass.getMethod("setEnabled", boolean.class);
            Method onStatusChanged = modClass.getDeclaredMethod("onStatusChanged", boolean.class);
            onStatusChanged.setAccessible(true);
            configInstance = instance;
            enabledMethod = enabled;
            setEnabledMethod = setEnabled;
            statusChangedMethod = onStatusChanged;
            available = instance != null;
        } catch (ClassNotFoundException ignored) {
            available = false;
        } catch (ReflectiveOperationException | LinkageError error) {
            available = false;
            CrpEngineClient.LOGGER.warn("Streamer Mode: Dynamic FPS API incompatible; skipping suppression", error);
        }
    }

    private static void applyResolved(boolean streamerModeEnabled) {
        try {
            if (streamerModeEnabled) {
                boolean currentEnabled = Boolean.TRUE.equals(enabledMethod.invoke(configInstance));
                if (!suppressing) {
                    savedPreviousEnabled = currentEnabled;
                    suppressing = true;
                }
                if (currentEnabled) {
                    setEnabledMethod.invoke(configInstance, Boolean.FALSE);
                    statusChangedMethod.invoke(null, Boolean.TRUE);
                    CrpEngineClient.LOGGER.info("Streamer Mode: silently suppressed Dynamic FPS throttling in-memory");
                }
            } else if (suppressing) {
                boolean restore = savedPreviousEnabled;
                suppressing = false;
                savedPreviousEnabled = false;
                boolean currentEnabled = Boolean.TRUE.equals(enabledMethod.invoke(configInstance));
                if (currentEnabled != restore) {
                    setEnabledMethod.invoke(configInstance, Boolean.valueOf(restore));
                    statusChangedMethod.invoke(null, Boolean.TRUE);
                    CrpEngineClient.LOGGER.info("Streamer Mode: restored Dynamic FPS throttling state (enabled={})", restore);
                }
            }
        } catch (ReflectiveOperationException | LinkageError error) {
            CrpEngineClient.LOGGER.warn("Streamer Mode: failed to sync Dynamic FPS state", error);
        }
    }
}
