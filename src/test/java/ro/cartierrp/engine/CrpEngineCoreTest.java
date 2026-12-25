package ro.cartierrp.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import net.minecraft.resources.Identifier;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ro.cartierrp.engine.atlas.StreamingAtlasStitcher;
import ro.cartierrp.engine.config.EngineConfig;
import ro.cartierrp.engine.model.ModelInterner;
import ro.cartierrp.engine.net.AttestationHook;
import ro.cartierrp.engine.net.PackReloadKeepalive;
import ro.cartierrp.engine.pack.PackSliceCache;
import ro.cartierrp.engine.pack.PooledZipPackReader;
import ro.cartierrp.engine.runtime.RuntimeOptimizer;
import ro.cartierrp.engine.shader.AdaptiveShaderCompiler;

class CrpEngineCoreTest {
    @Test
    void configRespectsDesktopDefaultsMobileProfileAndJvmOverrides(@TempDir Path tmp) throws IOException {
        Path cfgDir = tmp.resolve("config");
        Files.createDirectories(cfgDir);
        Files.writeString(
                cfgDir.resolve("crpoptimizerengine.json"),
                """
                {
                  "mobileLowRamMode": true,
                  "maxAtlasSize": 4096,
                  "workerThreads": 1,
                  "rendererBackend": "mobileglues",
                  "streamerMode": true
                }
                """,
                StandardCharsets.UTF_8);

        EngineConfig mob = EngineConfig.load(tmp);
        assertTrue(mob.mobileLowRamMode());
        assertEquals(4096, mob.maxAtlasSize());
        assertEquals(1, mob.workerThreads());
        assertEquals("mobileglues", mob.rendererBackend());
        assertTrue(mob.streamerMode());
        assertEquals(4096, StreamingAtlasStitcher.effectiveMaxAtlasSize(16384, mob));

        // Desktop zero-overhead profile
        Path desktopDir = tmp.resolve("desktop");
        Files.createDirectories(desktopDir.resolve("config"));
        Files.writeString(
                desktopDir.resolve("config/crpoptimizerengine.json"),
                """
                {
                  "mobileLowRamMode": false,
                  "maxAtlasSize": 0,
                  "workerThreads": 4
                }
                """,
                StandardCharsets.UTF_8);
        EngineConfig desk = EngineConfig.load(desktopDir);
        assertFalse(desk.mobileLowRamMode());
        assertEquals(16384, StreamingAtlasStitcher.effectiveMaxAtlasSize(16384, desk));
        assertEquals(1, EngineConfig.computeDefaultWorkers(false, 4096, 1280, 4));
        assertEquals(1, EngineConfig.computeDefaultWorkers(true, 12288, 4096, 8));

        // Legacy crpengine.json migration fallback
        Path legacyEngineDir = tmp.resolve("legacy-engine");
        Files.createDirectories(legacyEngineDir.resolve("config"));
        Files.writeString(
                legacyEngineDir.resolve("config/crpengine.json"),
                """
                {
                  "mobileLowRamMode": true,
                  "maxAtlasSize": 4096,
                  "workerThreads": 1,
                  "streamerMode": true
                }
                """,
                StandardCharsets.UTF_8);
        EngineConfig legacyEngine = EngineConfig.load(legacyEngineDir);
        assertTrue(legacyEngine.mobileLowRamMode());
        assertTrue(legacyEngine.streamerMode());
        assertTrue(Files.isRegularFile(legacyEngineDir.resolve("config/crpoptimizerengine.json")));

        // Legacy crppackoptimizer.json streamerMode migration fallback
        Path legacyPackDir = tmp.resolve("legacy-pack");
        Files.createDirectories(legacyPackDir.resolve("config"));
        Files.writeString(
                legacyPackDir.resolve("config/crppackoptimizer.json"),
                """
                {
                  "streamerMode": true
                }
                """,
                StandardCharsets.UTF_8);
        EngineConfig legacyPack = EngineConfig.load(legacyPackDir);
        assertTrue(legacyPack.streamerMode());
        assertTrue(Files.isRegularFile(legacyPackDir.resolve("config/crpoptimizerengine.json")));
    }

    @Test
    void pooledZipReaderAndSliceCachePreserveHardenedEocdWatermark(@TempDir Path tmp) throws Exception {
        byte[] texBytes = "PNG_FAKE_TEXTURE_DATA_0123456789_CARTIERRP".repeat(20).getBytes(StandardCharsets.UTF_8);
        byte[] jsonBytes = "{\"parent\":\"minecraft:block/cube_all\"}".getBytes(StandardCharsets.UTF_8);

        // Build two hardened ZIPs sharing identical asset content but distinct 64-byte CRP2 EOCD watermarks
        byte[] wmLobby = new byte[64];
        byte[] wmMain = new byte[64];
        System.arraycopy("CRP2LOBBY".getBytes(StandardCharsets.US_ASCII), 0, wmLobby, 0, 9);
        System.arraycopy("CRP2MAIN_".getBytes(StandardCharsets.US_ASCII), 0, wmMain, 0, 9);

        Path lobbyZip = tmp.resolve("lobby-pack.zip");
        Path mainZip = tmp.resolve("main-pack.zip");
        writeHardenedTestZip(lobbyZip, texBytes, jsonBytes, wmLobby, 5);
        writeHardenedTestZip(mainZip, texBytes, jsonBytes, wmMain, 7);

        PackSliceCache cache = new PackSliceCache(tmp.resolve("pack-cache"), 64L * 1024L * 1024L);

        try (PooledZipPackReader r1 = PooledZipPackReader.open(lobbyZip, cache)) {
            assertArrayEquals(wmLobby, r1.eocdComment());
            assertTrue(r1.contains("assets/cartier/textures/item/car.png"));
            assertArrayEquals(texBytes, r1.readBytes("assets/cartier/textures/item/car.png"));
            assertArrayEquals(jsonBytes, r1.readBytes("assets/cartier/models/item/car.json"));
            cache.flushIndex(r1.packArchiveKey());
        }

        // Concurrent reads + slice cache hit on warm Main switch
        try (PooledZipPackReader r2 = PooledZipPackReader.open(mainZip, cache)) {
            assertArrayEquals(wmMain, r2.eocdComment());
            assertNotEquals(r2.eocdComment()[4], wmLobby[4]);
            ExecutorService pool = Executors.newFixedThreadPool(4);
            CountDownLatch latch = new CountDownLatch(16);
            AtomicInteger ok = new AtomicInteger();
            for (int i = 0; i < 16; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        byte[] read = r2.readBytes((idx % 2 == 0)
                                ? "assets/cartier/textures/item/car.png"
                                : "assets/cartier/models/item/car.json");
                        if (read != null && read.length > 0) {
                            ok.incrementAndGet();
                        }
                    } catch (IOException ignored) {
                    } finally {
                        latch.countDown();
                    }
                });
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS));
            pool.shutdown();
            assertEquals(16, ok.get());
        }
        assertTrue(cache.totalCachedBytes() > 0);
    }

    @Test
    void atlasStitcherCapsWorkersAndOffHeapBudget(@TempDir Path tmp) {
        EngineConfig cfg = EngineConfig.load(tmp);
        AtomicInteger maxConcurrent = new AtomicInteger();
        AtomicInteger active = new AtomicInteger();
        ExecutorService backing = Executors.newFixedThreadPool(4);
        var bounded = StreamingAtlasStitcher.wrapBoundedExecutor(backing, cfg);

        List<java.util.concurrent.CompletableFuture<Void>> futures = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            futures.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                int cur = active.incrementAndGet();
                maxConcurrent.accumulateAndGet(cur, Math::max);
                try {
                    Thread.sleep(15);
                } catch (InterruptedException ignored) {
                } finally {
                    active.decrementAndGet();
                }
            }, bounded));
        }
        futures.forEach(java.util.concurrent.CompletableFuture::join);
        backing.shutdown();
        assertTrue(maxConcurrent.get() <= cfg.workerThreads());

        assertEquals(0, StreamingAtlasStitcher.computeDownscaleShift(4096L * 4096L / 2, 4096));
        assertTrue(StreamingAtlasStitcher.computeDownscaleShift(8192L * 8192L, 4096) >= 1);

        try (var band = new StreamingAtlasStitcher.OffHeapBandBuffer(4096, 128, 16L * 1024L * 1024L)) {
            assertNotEquals(0L, band.address());
            assertTrue(StreamingAtlasStitcher.activeBudgetBytes() >= band.byteSize());
        }
        assertEquals(0L, StreamingAtlasStitcher.activeBudgetBytes());
    }

    @Test
    void modelInternerDeduplicatesAndClearsCleanly() {
        ModelInterner.clearTransientTables();
        Identifier a = Identifier.fromNamespaceAndPath("cartier", "item/car_wheel");
        Identifier b = Identifier.fromNamespaceAndPath("cartier", "item/car_wheel");
        assertNotSame(a, b);
        assertSame(ModelInterner.internId(a), ModelInterner.internId(b));

        Vector3fc v1 = new Vector3f(1.0f, 2.0f, 3.0f);
        Vector3fc v2 = new Vector3f(1.0f, 2.0f, 3.0f);
        assertSame(ModelInterner.internVector(v1), ModelInterner.internVector(v2));

        assertTrue(ModelInterner.trackedCount() >= 2);
        ModelInterner.clearTransientTables();
        assertEquals(0, ModelInterner.trackedCount());
    }

    @Test
    void shaderCompilerGuardsMobileAndZinkDrivers() {
        assertTrue(AdaptiveShaderCompiler.isGlProgramBinarySafe(
                "NVIDIA Corporation", "NVIDIA GeForce RTX 2060 SUPER/PCIe/SSE2", "4.6.0 NVIDIA 560.35", true, 1));
        assertFalse(AdaptiveShaderCompiler.isGlProgramBinarySafe(
                "GL4ES", "Holy GL4ES", "2.1 gl4es", true, 1));
        assertFalse(AdaptiveShaderCompiler.isGlProgramBinarySafe(
                "MobileGlues", "MobileGlues (OpenGL 4.0)", "4.0", true, 1));
        assertFalse(AdaptiveShaderCompiler.isGlProgramBinarySafe(
                "Mesa", "zink (Vulkan 1.3)", "4.6", true, 1));
        assertFalse(AdaptiveShaderCompiler.isGlProgramBinarySafe(
                "NVIDIA", "RTX 2060", "4.6.0", true, 0));

        String k1 = AdaptiveShaderCompiler.cacheKey("drv1", "terrain", "srcA");
        String k2 = AdaptiveShaderCompiler.cacheKey("drv1", "terrain", "srcB");
        assertNotEquals(k1, k2);
        assertEquals(32, k1.length());
    }

    @Test
    void glProgramBinaryCacheDefaultsToDisabled() throws IOException {
        Path tmpDir = Files.createTempDirectory("crpengine-cfg-test");
        try {
            EngineConfig cfg = EngineConfig.load(tmpDir);
            assertFalse(cfg.glProgramBinaryCache());
            AdaptiveShaderCompiler.init(cfg);
            assertFalse(AdaptiveShaderCompiler.isProgramBinaryCacheEnabled());
            assertFalse(AdaptiveShaderCompiler.tryLoadGlProgramBinary(1, "terrain", "src"));
        } finally {
            try (var walk = Files.walk(tmpDir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
    }

    @Test
    void runtimeOptimizerAndKeepaliveBehaveDeterministically() {
        RuntimeOptimizer.setStreamerModeActive(true);
        assertTrue(RuntimeOptimizer.isStreamerModeActive());
        assertFalse(RuntimeOptimizer.shouldCullDisplay(10.0 * 10.0, 1.0f));
        assertTrue(RuntimeOptimizer.shouldCullDisplay(200.0 * 200.0, 1.0f));
        assertFalse(RuntimeOptimizer.shouldCullDisplay(100.0 * 100.0, 3.0f));

        assertFalse(RuntimeOptimizer.shouldThrottleEntityAnim(10.0 * 10.0, 42));
        StringBuilder sb = RuntimeOptimizer.borrowFontScratch();
        sb.append("test");
        assertEquals(0, RuntimeOptimizer.borrowFontScratch().length());

        PackReloadKeepalive.setReloadActive(true);
        assertTrue(PackReloadKeepalive.isReloadActive());
        PackReloadKeepalive.setReloadActive(false);
        assertFalse(PackReloadKeepalive.isReloadActive());

        String t1 = AttestationHook.buildAttestationToken("nonce123", "devABC");
        String t2 = AttestationHook.buildAttestationToken("nonce123", "devABC");
        assertEquals(t1, t2);
        assertTrue(t1.startsWith("crpe1:"));
    }

    /**
     * Writes a minimal ZIP archive with LFH extra padding (simulating HardenedZip v2.1)
     * and an exact 64-byte EOCD comment watermark.
     */
    private static void writeHardenedTestZip(
            Path out, byte[] texData, byte[] jsonData, byte[] eocdComment64, int lfhPadBytes) throws IOException {
        record Entry(String name, int method, byte[] raw, byte[] payload, long crc, long offset) {}
        List<Entry> list = new ArrayList<>();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();

        byte[][] payloads = {texData, jsonData};
        String[] names = {"assets/cartier/textures/item/car.png", "assets/cartier/models/item/car.json"};
        int[] methods = {8, 0}; // 1 deflated, 1 stored

        for (int i = 0; i < names.length; i++) {
            byte[] raw = payloads[i];
            byte[] comp = methods[i] == 8 ? deflateRaw(raw) : raw;
            CRC32 crc32 = new CRC32();
            crc32.update(raw);
            long offset = buf.size();
            byte[] nameBytes = names[i].getBytes(StandardCharsets.UTF_8);

            ByteBuffer lfh = ByteBuffer.allocate(30 + nameBytes.length + lfhPadBytes).order(ByteOrder.LITTLE_ENDIAN);
            lfh.putInt(0x04034B50);
            lfh.putShort((short) 20);
            lfh.putShort((short) 0);
            lfh.putShort((short) methods[i]);
            lfh.putShort((short) 0);
            lfh.putShort((short) 0);
            lfh.putInt((int) crc32.getValue());
            lfh.putInt(comp.length);
            lfh.putInt(raw.length);
            lfh.putShort((short) nameBytes.length);
            lfh.putShort((short) lfhPadBytes);
            lfh.put(nameBytes);
            for (int p = 0; p < lfhPadBytes; p++) {
                lfh.put((byte) 0x5A);
            }
            buf.write(lfh.array());
            buf.write(comp);
            list.add(new Entry(names[i], methods[i], raw, comp, crc32.getValue(), offset));
        }

        long cdOffset = buf.size();
        for (Entry e : list) {
            byte[] nameBytes = e.name.getBytes(StandardCharsets.UTF_8);
            ByteBuffer cen = ByteBuffer.allocate(46 + nameBytes.length).order(ByteOrder.LITTLE_ENDIAN);
            cen.putInt(0x02014B50);
            cen.putShort((short) 20);
            cen.putShort((short) 20);
            cen.putShort((short) 0);
            cen.putShort((short) e.method);
            cen.putShort((short) 0);
            cen.putShort((short) 0);
            cen.putInt((int) e.crc);
            cen.putInt(e.payload.length);
            cen.putInt(e.raw.length);
            cen.putShort((short) nameBytes.length);
            cen.putShort((short) 0);
            cen.putShort((short) 0);
            cen.putShort((short) 0);
            cen.putShort((short) 0);
            cen.putInt(0);
            cen.putInt((int) e.offset);
            cen.put(nameBytes);
            buf.write(cen.array());
        }
        long cdSize = buf.size() - cdOffset;

        ByteBuffer eocd = ByteBuffer.allocate(22 + eocdComment64.length).order(ByteOrder.LITTLE_ENDIAN);
        eocd.putInt(0x06054B50);
        eocd.putShort((short) 0);
        eocd.putShort((short) 0);
        eocd.putShort((short) list.size());
        eocd.putShort((short) list.size());
        eocd.putInt((int) cdSize);
        eocd.putInt((int) cdOffset);
        eocd.putShort((short) eocdComment64.length);
        eocd.put(eocdComment64);
        buf.write(eocd.array());

        Files.write(out, buf.toByteArray());
    }

    @Test
    void hardenedZipV21WithPreambleNonZeroDiskAndTrailingBytesParsesCleanly(@TempDir Path tmp) throws Exception {
        byte[] payload = "{\"atlas\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        byte[] deflated = deflateRaw(payload);
        CRC32 crc = new CRC32();
        crc.update(payload);

        byte[] preamble = new byte[3876];
        for (int i = 0; i < preamble.length; i++) {
            preamble[i] = (byte) (i * 31 + 7);
        }
        byte[] name = "o0/assets/minecraft/atlases/blocks.json".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream zipBody = new ByteArrayOutputStream();
        ByteBuffer lfh = ByteBuffer.allocate(30 + name.length).order(ByteOrder.LITTLE_ENDIAN);
        lfh.putInt(0x04034B50);
        lfh.putShort((short) 99);
        lfh.putShort((short) 0);
        lfh.putShort((short) 8);
        lfh.putShort((short) 0);
        lfh.putShort((short) 0);
        lfh.putInt((int) crc.getValue());
        lfh.putInt(deflated.length);
        lfh.putInt(payload.length);
        lfh.putShort((short) name.length);
        lfh.putShort((short) 0);
        lfh.put(name);
        zipBody.write(lfh.array());
        zipBody.write(deflated);

        int cdOffsetRelative = zipBody.size();
        ByteBuffer cen = ByteBuffer.allocate(46 + name.length).order(ByteOrder.LITTLE_ENDIAN);
        cen.putInt(0x02014B50);
        cen.putShort((short) 20);
        cen.putShort((short) 99);
        cen.putShort((short) 0);
        cen.putShort((short) 8);
        cen.putShort((short) 0);
        cen.putShort((short) 0);
        cen.putInt((int) crc.getValue());
        cen.putInt(deflated.length);
        cen.putInt(payload.length);
        cen.putShort((short) name.length);
        cen.putShort((short) 0);
        cen.putShort((short) 0);
        cen.putShort((short) 0);
        cen.putShort((short) 0);
        cen.putInt(0);
        cen.putInt(0); // relative local header offset 0 -> shifted by preamble=3876
        cen.put(name);
        zipBody.write(cen.array());
        int cdSize = zipBody.size() - cdOffsetRelative;

        byte[] trailing = new byte[86];
        System.arraycopy("CRP2TRAIL".getBytes(StandardCharsets.US_ASCII), 0, trailing, 0, 9);
        ByteBuffer eocd = ByteBuffer.allocate(22 + trailing.length).order(ByteOrder.LITTLE_ENDIAN);
        eocd.putInt(0x06054B50);
        eocd.putShort((short) 1); // HardenedZip v2.1 decoy diskNum=1
        eocd.putShort((short) 1); // decoy cdDisk=1
        eocd.putShort((short) 1);
        eocd.putShort((short) 1);
        eocd.putInt(cdSize);
        eocd.putInt(cdOffsetRelative); // unadjusted cdOff (preamble=3876)
        eocd.putShort((short) 0); // comLen=0 with 86 trailing watermark bytes
        eocd.put(trailing);
        zipBody.write(eocd.array());

        ByteArrayOutputStream full = new ByteArrayOutputStream(preamble.length + zipBody.size());
        full.write(preamble);
        full.write(zipBody.toByteArray());
        Path z = tmp.resolve("hardened-v21.zip");
        Files.write(z, full.toByteArray());

        PackSliceCache cache = new PackSliceCache(tmp.resolve("cache"), 16L * 1024L * 1024L);
        try (PooledZipPackReader r = PooledZipPackReader.open(z, cache)) {
            assertArrayEquals(trailing, r.eocdComment());
            assertTrue(r.contains("o0/assets/minecraft/atlases/blocks.json"));
            assertArrayEquals(payload, r.readBytes("o0/assets/minecraft/atlases/blocks.json"));
        }
    }

    @Test
    void truncatedEocdCommentThrowsIOException(@TempDir Path tmp) throws Exception {
        byte[] raw = "ok".getBytes(StandardCharsets.UTF_8);
        byte[] wm = new byte[64];
        System.arraycopy("CRP2TRUNC".getBytes(StandardCharsets.US_ASCII), 0, wm, 0, 9);
        Path z = tmp.resolve("full.zip");
        writeHardenedTestZip(z, raw, raw, wm, 0);
        byte[] full = Files.readAllBytes(z);
        // Truncate trailing 20 bytes so declared comLen=64 has avail=44
        Path trunc = tmp.resolve("trunc-eocd.zip");
        Files.write(trunc, java.util.Arrays.copyOf(full, full.length - 20));
        assertThrows(IOException.class, () -> {
            try (PooledZipPackReader ignored = PooledZipPackReader.open(trunc, null)) {
                // expected IOException
            }
        });
    }

    private static byte[] deflateRaw(byte[] input) {
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        def.setInput(input);
        def.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(input.length);
        byte[] tmp = new byte[1024];
        while (!def.finished()) {
            int n = def.deflate(tmp);
            out.write(tmp, 0, n);
        }
        def.end();
        return out.toByteArray();
    }
}
