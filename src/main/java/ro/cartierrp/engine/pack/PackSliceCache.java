package ro.cartierrp.engine.pack;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Clean-room SHA-256 content-addressed disk slice cache at {@code ~/.cartierrp/pack-cache/}.
 *
 * <p>Accelerates Lobby -&gt; Main warm pack switches (&lt; 2s) while preserving {@code crpresourcepacksecurity}
 * {@code CRP2} EOCD watermarks and never caching short-lived signed download URLs.
 */
public final class PackSliceCache {
    private static final HexFormat HEX = HexFormat.of();
    private static final int INDEX_MAGIC = 0x43525031; // "CRP1"

    private final Path cacheRoot;
    private final Path indexDir;
    private final Path slicesDir;
    private final long maxBytes;
    private final ConcurrentHashMap<String, ConcurrentHashMap<String, String>> archiveEntryHashes = new ConcurrentHashMap<>();
    private final AtomicLong totalCachedBytes = new AtomicLong(0);

    public PackSliceCache(Path cacheRoot, long maxBytes) {
        this.cacheRoot = cacheRoot;
        this.indexDir = cacheRoot.resolve("index");
        this.slicesDir = cacheRoot.resolve("slices");
        this.maxBytes = Math.max(16L * 1024L * 1024L, maxBytes);
        try {
            Files.createDirectories(indexDir);
            Files.createDirectories(slicesDir);
            this.totalCachedBytes.set(scanInitialSize());
        } catch (IOException ignored) {
        }
    }

    /**
     * Computes a deterministic archive fingerprint over file size, filename, and EOCD watermark comment,
     * keeping per-player {@code CRP2} EOCD metadata distinct while sharing immutable SHA-256 asset slices.
     */
    public static String computeArchiveFingerprint(Path zipPath, long fileSize, byte[] eocdComment) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(zipPath.getFileName().toString().getBytes(StandardCharsets.UTF_8));
            md.update((byte) '|');
            md.update(Long.toString(fileSize).getBytes(StandardCharsets.US_ASCII));
            md.update((byte) '|');
            if (eocdComment != null && eocdComment.length > 0) {
                md.update(eocdComment);
            }
            return HEX.formatHex(md.digest()).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(byte[] data) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public void registerArchiveIndex(String archiveKey, Map<String, PooledZipPackReader.EntryMeta> entries) {
        ConcurrentHashMap<String, String> map = archiveEntryHashes.computeIfAbsent(archiveKey, k -> loadIndex(k));
        if (map.isEmpty() && entries != null && !entries.isEmpty()) {
            // Index populates lazily on first cache write; ensure entries map stays bounded to active archive
            archiveEntryHashes.putIfAbsent(archiveKey, map);
        }
    }

    public byte[] getSlice(String archiveKey, PooledZipPackReader.EntryMeta meta) {
        ConcurrentHashMap<String, String> map = archiveEntryHashes.get(archiveKey);
        if (map == null) {
            return null;
        }
        String key = entryKey(meta);
        String sha256 = map.get(key);
        if (sha256 == null) {
            return null;
        }
        Path sliceFile = slicePath(sha256);
        if (!Files.isRegularFile(sliceFile)) {
            map.remove(key);
            return null;
        }
        try (FileChannel ch = FileChannel.open(sliceFile, StandardOpenOption.READ)) {
            long sz = ch.size();
            if (sz <= 0 || sz > Integer.MAX_VALUE) {
                return null;
            }
            if (meta.uncompressedSize() > 0 && sz != meta.uncompressedSize()) {
                return null;
            }
            byte[] buf = new byte[(int) sz];
            ByteBuffer bb = ByteBuffer.wrap(buf);
            while (bb.hasRemaining()) {
                if (ch.read(bb) < 0) {
                    return null;
                }
            }
            if (!sha256Hex(buf).equals(sha256)) {
                return null;
            }
            return buf;
        } catch (IOException ignored) {
            return null;
        }
    }

    public void putSlice(String archiveKey, PooledZipPackReader.EntryMeta meta, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        String sha256 = sha256Hex(bytes);
        Path sliceFile = slicePath(sha256);
        try {
            if (!Files.isRegularFile(sliceFile)) {
                Files.createDirectories(sliceFile.getParent());
                Path tmp = sliceFile.resolveSibling(sha256 + ".tmp");
                Files.write(tmp, bytes);
                Files.move(tmp, sliceFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                long after = totalCachedBytes.addAndGet(bytes.length);
                if (after > maxBytes) {
                    evictOldest();
                }
            }
            ConcurrentHashMap<String, String> map = archiveEntryHashes.computeIfAbsent(archiveKey, k -> new ConcurrentHashMap<>());
            map.put(entryKey(meta), sha256);
        } catch (IOException ignored) {
        }
    }

    public void flushIndex(String archiveKey) {
        ConcurrentHashMap<String, String> map = archiveEntryHashes.get(archiveKey);
        if (map == null || map.isEmpty()) {
            return;
        }
        Path idx = indexDir.resolve(archiveKey + ".idx");
        Path tmp = indexDir.resolve(archiveKey + ".idx.tmp");
        try {
            Files.createDirectories(indexDir);
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                out.writeInt(INDEX_MAGIC);
                out.writeInt(map.size());
                for (var e : map.entrySet()) {
                    out.writeUTF(e.getKey());
                    out.writeUTF(e.getValue());
                }
            }
            Files.move(tmp, idx, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
        }
    }

    private ConcurrentHashMap<String, String> loadIndex(String archiveKey) {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        Path idx = indexDir.resolve(archiveKey + ".idx");
        if (!Files.isRegularFile(idx)) {
            return map;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(idx)))) {
            if (in.readInt() != INDEX_MAGIC) {
                return map;
            }
            int count = in.readInt();
            for (int i = 0; i < count && i < 200_000; i++) {
                String k = in.readUTF();
                String v = in.readUTF();
                map.put(k, v);
            }
        } catch (IOException ignored) {
        }
        return map;
    }

    private static String entryKey(PooledZipPackReader.EntryMeta meta) {
        return meta.name()
                + "|"
                + Long.toHexString(meta.crc32())
                + "|"
                + meta.uncompressedSize()
                + "|"
                + meta.compressedSize();
    }

    private Path slicePath(String sha256) {
        return slicesDir.resolve(sha256.substring(0, 2)).resolve(sha256 + ".bin");
    }

    private long scanInitialSize() {
        try (var stream = Files.walk(slicesDir)) {
            return stream.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException e) {
                            return 0L;
                        }
                    })
                    .sum();
        } catch (IOException e) {
            return 0L;
        }
    }

    private synchronized void evictOldest() {
        long target = (long) (maxBytes * 0.80);
        if (totalCachedBytes.get() <= maxBytes) {
            return;
        }
        try (var stream = Files.walk(slicesDir)) {
            var files = stream.filter(Files::isRegularFile)
                    .sorted(Comparator.comparingLong(p -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis();
                        } catch (IOException e) {
                            return 0L;
                        }
                    }))
                    .toList();
            long cur = totalCachedBytes.get();
            for (Path p : files) {
                if (cur <= target) {
                    break;
                }
                try {
                    long sz = Files.size(p);
                    if (Files.deleteIfExists(p)) {
                        cur -= sz;
                    }
                } catch (IOException ignored) {
                }
            }
            totalCachedBytes.set(Math.max(0L, cur));
        } catch (IOException ignored) {
        }
    }

    public Path cacheRoot() { return cacheRoot; }
    public long totalCachedBytes() { return totalCachedBytes.get(); }
}
