package ro.cartierrp.engine.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Clean-room runtime configuration for {@code ro.cartierrp.engine}.
 *
 * <p>Precedence: JVM system properties ({@code -Dcrp.engine.*}) &gt; {@code config/crpoptimizerengine.json}
 * &gt; legacy {@code config/crpengine.json} &gt; hardware-aware desktop defaults (zero mobile overhead on desktop).
 */
public final class EngineConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final CopyOnWriteArrayList<Consumer<Boolean>> STREAMER_LISTENERS = new CopyOnWriteArrayList<>();

    public static final int DEFAULT_MOBILE_ATLAS_LIMIT = 4096;

    private final Path configFile;
    private final boolean mobileLowRamMode;
    private final int maxAtlasSize;
    private final int workerThreads;
    private final int atlasMemoryBudgetMiB;
    private final String rendererBackend;
    private final int shaderCompileBudgetMs;
    private final long keepaliveIntervalMs;
    private volatile boolean streamerMode;
    private final boolean attestationEnabled;
    private final boolean glProgramBinaryCache;
    private final int displayCullDistance;
    private final int entityAnimLodDistance;
    private final long sliceCacheMaxBytes;
    private final Path packCacheDir;
    private final Path shaderCacheDir;

    private EngineConfig(
            Path configFile,
            boolean mobileLowRamMode,
            int maxAtlasSize,
            int workerThreads,
            int atlasMemoryBudgetMiB,
            String rendererBackend,
            int shaderCompileBudgetMs,
            long keepaliveIntervalMs,
            boolean streamerMode,
            boolean attestationEnabled,
            boolean glProgramBinaryCache,
            int displayCullDistance,
            int entityAnimLodDistance,
            long sliceCacheMaxBytes,
            Path packCacheDir,
            Path shaderCacheDir) {
        this.configFile = configFile;
        this.mobileLowRamMode = mobileLowRamMode;
        this.maxAtlasSize = maxAtlasSize;
        this.workerThreads = workerThreads;
        this.atlasMemoryBudgetMiB = atlasMemoryBudgetMiB;
        this.rendererBackend = rendererBackend;
        this.shaderCompileBudgetMs = shaderCompileBudgetMs;
        this.keepaliveIntervalMs = keepaliveIntervalMs;
        this.streamerMode = streamerMode;
        this.attestationEnabled = attestationEnabled;
        this.glProgramBinaryCache = glProgramBinaryCache;
        this.displayCullDistance = displayCullDistance;
        this.entityAnimLodDistance = entityAnimLodDistance;
        this.sliceCacheMaxBytes = sliceCacheMaxBytes;
        this.packCacheDir = packCacheDir;
        this.shaderCacheDir = shaderCacheDir;
    }

    public static EngineConfig load(Path gameDir) {
        Path configDir = gameDir.resolve("config");
        Path configFile = configDir.resolve("crpoptimizerengine.json");
        Path legacyEngineFile = configDir.resolve("crpengine.json");
        Path legacyPackOptFile = configDir.resolve("crppackoptimizer.json");
        JsonObject json = readOrNull(configFile);
        if (json == null) {
            json = readOrNull(legacyEngineFile);
        }
        JsonObject legacyPackOpt = json == null ? readOrNull(legacyPackOptFile) : null;

        long systemRamMb = detectSystemRamMb();
        long jvmMaxMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());

        boolean mobile = boolProp(
                "crp.engine.mobile",
                json != null && json.has("mobileLowRamMode") && json.get("mobileLowRamMode").getAsBoolean());

        int configuredAtlas = intProp(
                "crp.engine.atlasLimit",
                json != null && json.has("maxAtlasSize") ? json.get("maxAtlasSize").getAsInt() : 0);
        int maxAtlas = configuredAtlas > 0
                ? clampPow2(configuredAtlas, 1024, 32768)
                : (mobile ? DEFAULT_MOBILE_ATLAS_LIMIT : 0);

        int configuredWorkers = intProp(
                "crp.engine.workers",
                json != null && json.has("workerThreads") ? json.get("workerThreads").getAsInt() : 0);
        int workers = configuredWorkers > 0
                ? Math.max(1, Math.min(8, configuredWorkers))
                : computeDefaultWorkers(mobile, systemRamMb, jvmMaxMb, cores);

        int budgetMiB = mobile || isLowRam(systemRamMb, jvmMaxMb) ? 64 : (systemRamMb <= 8192 ? 96 : 192);

        String renderer = strProp(
                "crp.engine.renderer",
                json != null && json.has("rendererBackend") ? json.get("rendererBackend").getAsString() : "auto");

        int shaderBudgetMs = json != null && json.has("shaderCompileBudgetMs")
                ? Math.max(2, Math.min(50, json.get("shaderCompileBudgetMs").getAsInt()))
                : (mobile ? 4 : 8);

        long keepaliveMs = json != null && json.has("keepaliveIntervalMs")
                ? Math.max(250L, Math.min(10_000L, json.get("keepaliveIntervalMs").getAsLong()))
                : 1500L;

        boolean streamer = boolProp(
                "crp.engine.streamerMode",
                (json != null && json.has("streamerMode") && json.get("streamerMode").getAsBoolean())
                        || (legacyPackOpt != null && legacyPackOpt.has("streamerMode") && legacyPackOpt.get("streamerMode").getAsBoolean()));

        boolean attestation = boolProp(
                "crp.engine.attestation",
                json == null || !json.has("attestationEnabled") || json.get("attestationEnabled").getAsBoolean());

        boolean glProgramBinaryCache = boolProp(
                "crp.engine.glProgramBinaryCache",
                json != null && json.has("glProgramBinaryCache") && json.get("glProgramBinaryCache").getAsBoolean());

        int displayCullDist = json != null && json.has("displayCullDistance")
                ? Math.max(24, Math.min(256, json.get("displayCullDistance").getAsInt()))
                : (mobile ? 48 : 80);

        int animLodDist = json != null && json.has("entityAnimLodDistance")
                ? Math.max(16, Math.min(128, json.get("entityAnimLodDistance").getAsInt()))
                : (mobile ? 20 : 36);

        long sliceCacheMb = json != null && json.has("sliceCacheMaxMb")
                ? Math.max(64L, Math.min(4096L, json.get("sliceCacheMaxMb").getAsLong()))
                : (mobile ? 256L : 512L);

        Path cacheBase = resolveCacheRoot(gameDir);
        EngineConfig cfg = new EngineConfig(
                configFile,
                mobile,
                maxAtlas,
                workers,
                budgetMiB,
                renderer.toLowerCase(Locale.ROOT),
                shaderBudgetMs,
                keepaliveMs,
                streamer,
                attestation,
                glProgramBinaryCache,
                displayCullDist,
                animLodDist,
                sliceCacheMb * 1024L * 1024L,
                cacheBase.resolve("pack-cache"),
                cacheBase.resolve("shader-cache"));

        if (json == null || !Files.isRegularFile(configFile)) {
            cfg.writeDefaultIfMissing(configFile);
        }
        return cfg;
    }

    public static int computeDefaultWorkers(boolean mobile, long systemRamMb, long jvmMaxMb, int cores) {
        if (mobile || isLowRam(systemRamMb, jvmMaxMb)) {
            return 1;
        }
        if (systemRamMb > 0 && systemRamMb <= 6144 || jvmMaxMb <= 2048) {
            return Math.min(2, cores);
        }
        return Math.max(2, Math.min(4, cores / 2));
    }

    private static boolean isLowRam(long systemRamMb, long jvmMaxMb) {
        return (systemRamMb > 0 && systemRamMb <= 4608) || jvmMaxMb <= 1536;
    }

    private static Path resolveCacheRoot(Path gameDir) {
        String custom = System.getProperty("crp.engine.cacheDir");
        if (custom != null && !custom.isBlank()) {
            return Path.of(custom);
        }
        String userHome = System.getProperty("user.home");
        if (userHome != null && !userHome.isBlank()) {
            Path home = Path.of(userHome);
            if (Files.isDirectory(home) && Files.isWritable(home)) {
                return home.resolve(".cartierrp");
            }
        }
        return gameDir.resolve(".cartierrp");
    }

    private void writeDefaultIfMissing(Path configFile) {
        try {
            if (Files.exists(configFile)) {
                return;
            }
            Files.createDirectories(configFile.getParent());
            JsonObject obj = new JsonObject();
            obj.addProperty("configVersion", 1);
            obj.addProperty("mobileLowRamMode", mobileLowRamMode);
            obj.addProperty("maxAtlasSize", maxAtlasSize);
            obj.addProperty("workerThreads", workerThreads);
            obj.addProperty("rendererBackend", rendererBackend);
            obj.addProperty("shaderCompileBudgetMs", shaderCompileBudgetMs);
            obj.addProperty("keepaliveIntervalMs", keepaliveIntervalMs);
            obj.addProperty("streamerMode", streamerMode);
            obj.addProperty("attestationEnabled", attestationEnabled);
            obj.addProperty("glProgramBinaryCache", glProgramBinaryCache);
            obj.addProperty("displayCullDistance", displayCullDistance);
            obj.addProperty("entityAnimLodDistance", entityAnimLodDistance);
            obj.addProperty("sliceCacheMaxMb", sliceCacheMaxBytes / (1024L * 1024L));
            Files.writeString(configFile, GSON.toJson(obj), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    private static JsonObject readOrNull(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean boolProp(String key, boolean fallback) {
        String v = System.getProperty(key);
        return v != null && !v.isBlank() ? Boolean.parseBoolean(v.trim()) : fallback;
    }

    private static int intProp(String key, int fallback) {
        String v = System.getProperty(key);
        if (v == null || v.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String strProp(String key, String fallback) {
        String v = System.getProperty(key);
        return v != null && !v.isBlank() ? v.trim() : fallback;
    }

    private static int clampPow2(int value, int min, int max) {
        int clamped = Math.max(min, Math.min(max, value));
        int p = Integer.highestOneBit(clamped);
        return p < clamped && p * 2 <= max ? p * 2 : p;
    }

    @SuppressWarnings("deprecation")
    private static long detectSystemRamMb() {
        try {
            var bean = ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean sunBean) {
                return sunBean.getTotalMemorySize() / (1024L * 1024L);
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    public static void registerStreamerModeListener(Consumer<Boolean> listener) {
        if (listener != null && !STREAMER_LISTENERS.contains(listener)) {
            STREAMER_LISTENERS.add(listener);
        }
    }

    public static void clearStreamerModeListenersForTest() {
        STREAMER_LISTENERS.clear();
    }

    public synchronized void setStreamerMode(boolean enabled) {
        this.streamerMode = enabled;
        try {
            JsonObject obj = readOrNull(configFile);
            if (obj == null) {
                obj = toJsonObject();
            }
            obj.addProperty("streamerMode", enabled);
            if (configFile.getParent() != null) {
                Files.createDirectories(configFile.getParent());
            }
            Files.writeString(configFile, GSON.toJson(obj), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
        for (Consumer<Boolean> listener : STREAMER_LISTENERS) {
            try {
                listener.accept(enabled);
            } catch (Throwable ignored) {
            }
        }
    }

    private JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("configVersion", 1);
        obj.addProperty("mobileLowRamMode", mobileLowRamMode);
        obj.addProperty("maxAtlasSize", maxAtlasSize);
        obj.addProperty("workerThreads", workerThreads);
        obj.addProperty("rendererBackend", rendererBackend);
        obj.addProperty("shaderCompileBudgetMs", shaderCompileBudgetMs);
        obj.addProperty("keepaliveIntervalMs", keepaliveIntervalMs);
        obj.addProperty("streamerMode", streamerMode);
        obj.addProperty("attestationEnabled", attestationEnabled);
        obj.addProperty("glProgramBinaryCache", glProgramBinaryCache);
        obj.addProperty("displayCullDistance", displayCullDistance);
        obj.addProperty("entityAnimLodDistance", entityAnimLodDistance);
        obj.addProperty("sliceCacheMaxMb", sliceCacheMaxBytes / (1024L * 1024L));
        return obj;
    }

    public boolean mobileLowRamMode() { return mobileLowRamMode; }
    public int maxAtlasSize() { return maxAtlasSize; }
    public int workerThreads() { return workerThreads; }
    public int atlasMemoryBudgetMiB() { return atlasMemoryBudgetMiB; }
    public String rendererBackend() { return rendererBackend; }
    public int shaderCompileBudgetMs() { return shaderCompileBudgetMs; }
    public long keepaliveIntervalMs() { return keepaliveIntervalMs; }
    public boolean streamerMode() { return streamerMode; }
    public boolean attestationEnabled() { return attestationEnabled; }
    public boolean glProgramBinaryCache() { return glProgramBinaryCache; }
    public int displayCullDistance() { return displayCullDistance; }
    public int entityAnimLodDistance() { return entityAnimLodDistance; }
    public long sliceCacheMaxBytes() { return sliceCacheMaxBytes; }
    public Path packCacheDir() { return packCacheDir; }
    public Path shaderCacheDir() { return shaderCacheDir; }
}
