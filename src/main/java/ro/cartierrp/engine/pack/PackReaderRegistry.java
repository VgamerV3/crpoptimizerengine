package ro.cartierrp.engine.pack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Global registry coordinating {@link PooledZipPackReader} and {@link PackSliceCache} instances
 * per archive path so Minecraft's {@code FilePackResources} reads use pooled zero-copy slices.
 */
public final class PackReaderRegistry {
    private static volatile PackSliceCache sliceCache;
    private static final ConcurrentHashMap<Path, PooledZipPackReader> OPEN_READERS = new ConcurrentHashMap<>();

    private PackReaderRegistry() {}

    public static void init(Path packCacheDir, long maxBytes) {
        sliceCache = new PackSliceCache(packCacheDir, maxBytes);
    }

    public static PooledZipPackReader acquire(Path zipPath) throws IOException {
        if (zipPath == null) {
            return null;
        }
        Path norm = zipPath.toAbsolutePath().normalize();
        PooledZipPackReader existing = OPEN_READERS.get(norm);
        if (existing != null) {
            return existing;
        }
        PooledZipPackReader opened = PooledZipPackReader.open(norm, sliceCache);
        PooledZipPackReader prev = OPEN_READERS.putIfAbsent(norm, opened);
        if (prev != null) {
            opened.close();
            return prev;
        }
        return opened;
    }

    public static void release(Path zipPath) {
        if (zipPath == null) {
            return;
        }
        Path norm = zipPath.toAbsolutePath().normalize();
        PooledZipPackReader reader = OPEN_READERS.remove(norm);
        if (reader != null) {
            if (sliceCache != null) {
                sliceCache.flushIndex(reader.packArchiveKey());
            }
            try {
                reader.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static PackSliceCache sliceCache() {
        return sliceCache;
    }
}
