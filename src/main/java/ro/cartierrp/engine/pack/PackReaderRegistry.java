package ro.cartierrp.engine.pack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Global reference-counted registry coordinating {@link PooledZipPackReader} and {@link PackSliceCache}
 * instances per archive path so Minecraft's {@code FilePackResources} reads use pooled zero-copy slices.
 *
 * <p>MC 26.3's {@code FilePackResources$FileResourcesSupplier} creates separate {@code SharedZipFileAccess}
 * instances for {@code openMetadata()} and {@code openResources()}, and {@code finalize()} also calls
 * {@code close()}. Reference counting prevents closing/finalizing one access handle from closing a reader
 * that is still actively in use by another handle.
 */
public final class PackReaderRegistry {
    private static final class RefEntry {
        final PooledZipPackReader reader;
        final AtomicInteger refs = new AtomicInteger(1);

        RefEntry(PooledZipPackReader reader) {
            this.reader = reader;
        }
    }

    private static volatile PackSliceCache sliceCache;
    private static final ConcurrentHashMap<Path, RefEntry> OPEN_READERS = new ConcurrentHashMap<>();

    private PackReaderRegistry() {}

    public static void init(Path packCacheDir, long maxBytes) {
        sliceCache = new PackSliceCache(packCacheDir, maxBytes);
    }

    public static PooledZipPackReader acquire(Path zipPath) throws IOException {
        if (zipPath == null) {
            return null;
        }
        Path norm = zipPath.toAbsolutePath().normalize();
        while (true) {
            RefEntry existing = OPEN_READERS.get(norm);
            if (existing != null) {
                while (true) {
                    int cur = existing.refs.get();
                    if (cur <= 0 || existing.reader.isClosed()) {
                        break;
                    }
                    if (existing.refs.compareAndSet(cur, cur + 1)) {
                        return existing.reader;
                    }
                }
                OPEN_READERS.remove(norm, existing);
                continue;
            }
            PooledZipPackReader opened = PooledZipPackReader.open(norm, sliceCache);
            RefEntry fresh = new RefEntry(opened);
            RefEntry prev = OPEN_READERS.putIfAbsent(norm, fresh);
            if (prev == null) {
                return opened;
            }
            try {
                opened.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static void release(Path zipPath) {
        release(zipPath, null);
    }

    public static void release(Path zipPath, PooledZipPackReader expectedReader) {
        if (zipPath == null) {
            return;
        }
        Path norm = zipPath.toAbsolutePath().normalize();
        RefEntry entry = OPEN_READERS.get(norm);
        if (entry == null) {
            return;
        }
        if (expectedReader != null && entry.reader != expectedReader) {
            return;
        }
        int remaining = entry.refs.decrementAndGet();
        if (remaining > 0) {
            return;
        }
        if (remaining < 0) {
            entry.refs.set(0);
            return;
        }
        if (OPEN_READERS.remove(norm, entry)) {
            if (sliceCache != null) {
                sliceCache.flushIndex(entry.reader.packArchiveKey());
            }
            try {
                entry.reader.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static PackSliceCache sliceCache() {
        return sliceCache;
    }
}
