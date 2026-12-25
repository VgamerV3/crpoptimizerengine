package ro.cartierrp.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ro.cartierrp.engine.pack.PackSliceCache;
import ro.cartierrp.engine.pack.PooledZipPackReader;

/**
 * Regression tests for HardenedZip CEN (crc=0, uncompressedSize=0) cache hits
 * and malformed/truncated ZIP parser boundaries in {@link PooledZipPackReader} / {@link PackSliceCache}.
 */
class CrpEngineHardenedZipRegressionTest {

    @Test
    void hardenedZipWithScrubbedCenSizesStillHitsPackSliceCacheOnWarmReload(@TempDir Path tmp) throws Exception {
        byte[] payload = "{\"parent\":\"minecraft:item/generated\",\"cartier\":\"ok\"}"
                .repeat(12)
                .getBytes(StandardCharsets.UTF_8);
        byte[] wm64 = new byte[64];
        System.arraycopy("CRP2TEST".getBytes(StandardCharsets.US_ASCII), 0, wm64, 0, 8);

        // Real HardenedZip v2.1 scrubs CEN crc32=0 and uncompressedSize=0 (HardenedZip.java:533).
        Path zipPath = tmp.resolve("hardened-scrubbed-cen.zip");
        Files.write(zipPath, buildZip("assets/cartier/models/item/test.json", payload, wm64, true, false));

        Path cacheDir = tmp.resolve("pack-cache");
        PackSliceCache coldCache = new PackSliceCache(cacheDir, 64L * 1024L * 1024L);
        try (PooledZipPackReader r = PooledZipPackReader.open(zipPath, coldCache)) {
            assertArrayEquals(payload, r.readBytes("assets/cartier/models/item/test.json"));
            coldCache.flushIndex(r.packArchiveKey());
        }

        PackSliceCache warmCache = new PackSliceCache(cacheDir, 64L * 1024L * 1024L);
        try (PooledZipPackReader rWarm = PooledZipPackReader.open(zipPath, warmCache)) {
            PooledZipPackReader.EntryMeta meta = rWarm.meta("assets/cartier/models/item/test.json");
            assertNotNull(meta);
            assertEquals(0L, meta.uncompressedSize());
            byte[] cached = warmCache.getSlice(rWarm.packArchiveKey(), meta);
            assertNotNull(cached, "PackSliceCache.getSlice must hit on HardenedZip entries with CEN uncompressedSize=0");
            assertArrayEquals(payload, cached);
        }
    }

    @Test
    void truncatedDeflateStreamThrowsIOExceptionAndDoesNotPoisonCache(@TempDir Path tmp) throws Exception {
        byte[] payload = "CARTIER_RP_DEFLATE_TRUNCATION_TEST_".repeat(80).getBytes(StandardCharsets.UTF_8);
        Path zipPath = tmp.resolve("truncated-deflate.zip");
        Files.write(zipPath, buildZip("assets/cartier/truncated.txt", payload, new byte[0], false, true));

        PackSliceCache cache = new PackSliceCache(tmp.resolve("cache"), 16L * 1024L * 1024L);
        try (PooledZipPackReader r = PooledZipPackReader.open(zipPath, cache)) {
            assertThrows(IOException.class, () -> r.readBytes("assets/cartier/truncated.txt"));
        }
        assertEquals(0L, cache.totalCachedBytes(), "Truncated deflate output must never be cached");
    }

    @Test
    void truncatedCentralDirectoryWithNonZeroEntryCountThrowsIOException(@TempDir Path tmp) throws Exception {
        byte[] valid = buildZip("a.txt", "hello".getBytes(StandardCharsets.UTF_8), new byte[0], false, false);
        byte[] corrupt = valid.clone();
        int eocdOff = corrupt.length - 22;
        // Shrink cdSize to 10 (< 46) while entryCount remains 1
        ByteBuffer.wrap(corrupt).order(ByteOrder.LITTLE_ENDIAN).putInt(eocdOff + 12, 10);
        Path zipPath = tmp.resolve("truncated-cd.zip");
        Files.write(zipPath, corrupt);

        assertThrows(IOException.class, () -> {
            try (PooledZipPackReader ignored = PooledZipPackReader.open(zipPath, null)) {
                // expected IOException
            }
        });
    }

    @Test
    void registryReferenceCountKeepsReaderAliveUntilFinalRelease(@TempDir Path tmp) throws Exception {
        byte[] payload = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        Path zipPath = tmp.resolve("refcount-pack.zip");
        Files.write(zipPath, buildZip("assets/cartier/test.json", payload, new byte[0], false, false));

        ro.cartierrp.engine.pack.PackReaderRegistry.init(tmp.resolve("cache"), 16L * 1024L * 1024L);
        PooledZipPackReader metaHandle = ro.cartierrp.engine.pack.PackReaderRegistry.acquire(zipPath);
        PooledZipPackReader resHandle = ro.cartierrp.engine.pack.PackReaderRegistry.acquire(zipPath);
        assertSame(metaHandle, resHandle, "Handles for the same archive must share one PooledZipPackReader");

        // Closing the metadata handle must NOT close the active resources handle.
        ro.cartierrp.engine.pack.PackReaderRegistry.release(zipPath, metaHandle);
        assertFalse(resHandle.isClosed(), "Reader must remain open while second handle holds a ref");
        assertArrayEquals(payload, resHandle.readBytes("assets/cartier/test.json"));

        // Releasing the final handle closes the reader cleanly.
        ro.cartierrp.engine.pack.PackReaderRegistry.release(zipPath, resHandle);
        assertTrue(resHandle.isClosed(), "Reader must close once all refs are released");

        // Re-acquiring after close must transparently open a fresh working reader.
        PooledZipPackReader reopened = ro.cartierrp.engine.pack.PackReaderRegistry.acquire(zipPath);
        assertNotSame(resHandle, reopened);
        assertFalse(reopened.isClosed());
        assertArrayEquals(payload, reopened.readBytes("assets/cartier/test.json"));
        ro.cartierrp.engine.pack.PackReaderRegistry.release(zipPath, reopened);
    }

    private static byte[] buildZip(
            String name, byte[] raw, byte[] comment, boolean scrubCenCrcAndUncompSize, boolean truncateDeflate)
            throws IOException {
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        def.setInput(raw);
        def.finish();
        ByteArrayOutputStream defOut = new ByteArrayOutputStream();
        byte[] tmp = new byte[1024];
        while (!def.finished()) {
            int n = def.deflate(tmp);
            defOut.write(tmp, 0, n);
        }
        def.end();
        byte[] comp = defOut.toByteArray();
        if (truncateDeflate && comp.length > 8) {
            comp = Arrays.copyOf(comp, comp.length / 2);
        }

        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();

        ByteBuffer lfh = ByteBuffer.allocate(30 + nameBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        lfh.putInt(0x04034B50)
                .putShort((short) 20)
                .putShort((short) 0)
                .putShort((short) 8)
                .putShort((short) 0)
                .putShort((short) 0)
                .putInt(0)
                .putInt(scrubCenCrcAndUncompSize ? 0 : comp.length)
                .putInt(scrubCenCrcAndUncompSize ? 0 : raw.length)
                .putShort((short) nameBytes.length)
                .putShort((short) 0)
                .put(nameBytes);
        buf.write(lfh.array());
        buf.write(comp);

        int cdOff = buf.size();
        ByteBuffer cen = ByteBuffer.allocate(46 + nameBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        cen.putInt(0x02014B50)
                .putShort((short) 20)
                .putShort((short) 20)
                .putShort((short) 0)
                .putShort((short) 8)
                .putShort((short) 0)
                .putShort((short) 0)
                .putInt(0)
                .putInt(comp.length)
                .putInt(scrubCenCrcAndUncompSize ? 0 : raw.length)
                .putShort((short) nameBytes.length)
                .putShort((short) 0)
                .putShort((short) 0)
                .putShort((short) 0)
                .putShort((short) 0)
                .putInt(0)
                .putInt(0)
                .put(nameBytes);
        buf.write(cen.array());
        int cdSize = buf.size() - cdOff;

        ByteBuffer eocd = ByteBuffer.allocate(22 + comment.length).order(ByteOrder.LITTLE_ENDIAN);
        eocd.putInt(0x06054B50)
                .putShort((short) 0)
                .putShort((short) 0)
                .putShort((short) 1)
                .putShort((short) 1)
                .putInt(cdSize)
                .putInt(cdOff)
                .putShort((short) comment.length)
                .put(comment);
        buf.write(eocd.array());
        return buf.toByteArray();
    }
}
