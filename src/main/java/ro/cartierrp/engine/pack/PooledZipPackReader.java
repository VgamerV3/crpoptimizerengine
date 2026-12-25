package ro.cartierrp.engine.pack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Clean-room pooled zero-copy ZIP reader designed for large MC 26.3 resource packs,
 * including {@code crpresourcepacksecurity} HardenedZip v2.1 archives and 64-byte {@code CRP2} EOCD comments.
 *
 * <p>Uses positional {@link FileChannel} reads and a bounded pool of {@link Inflater} instances
 * + scratch buffers, avoiding {@link java.util.zip.ZipFile} per-entry allocations while preserving
 * exact EOCD watermarks and entry bytes.
 */
public final class PooledZipPackReader implements Closeable {
    private static final int SIG_EOCD = 0x06054B50;
    private static final int SIG_CEN = 0x02014B50;
    private static final int SIG_LOC = 0x04034B50;
    private static final int METHOD_STORED = 0;
    private static final int METHOD_DEFLATED = 8;
    private static final int MAX_EOCD_SCAN = 22 + 0xFFFF + 256;
    private static final int INFLATER_POOL_SIZE = 16;
    private static final int SCRATCH_BUF_SIZE = 32 * 1024;

    public record EntryMeta(
            String name,
            int method,
            long crc32,
            long compressedSize,
            long uncompressedSize,
            long localHeaderOffset) {}

    private static final class PoolSlot {
        final Inflater inflater = new Inflater(true);
        final byte[] inBuf = new byte[SCRATCH_BUF_SIZE];
        final byte[] outBuf = new byte[SCRATCH_BUF_SIZE];
    }

    private final Path zipPath;
    private final FileChannel channel;
    private final long fileSize;
    private final byte[] eocdComment;
    private final Map<String, EntryMeta> entries;
    private final ArrayBlockingQueue<PoolSlot> pool = new ArrayBlockingQueue<>(INFLATER_POOL_SIZE);
    private final PackSliceCache sliceCache;
    private final String packArchiveKey;
    private volatile boolean closed;

    private PooledZipPackReader(
            Path zipPath,
            FileChannel channel,
            long fileSize,
            byte[] eocdComment,
            Map<String, EntryMeta> entries,
            PackSliceCache sliceCache,
            String packArchiveKey) {
        this.zipPath = zipPath;
        this.channel = channel;
        this.fileSize = fileSize;
        this.eocdComment = eocdComment;
        this.entries = Collections.unmodifiableMap(entries);
        this.sliceCache = sliceCache;
        this.packArchiveKey = packArchiveKey;
    }

    public static PooledZipPackReader open(Path zipPath, PackSliceCache sliceCache) throws IOException {
        FileChannel ch = FileChannel.open(zipPath, StandardOpenOption.READ);
        boolean success = false;
        try {
            long size = ch.size();
            if (size < 22) {
                throw new IOException("ZIP archive too small: " + zipPath);
            }
            int tailLen = (int) Math.min(size, MAX_EOCD_SCAN);
            ByteBuffer tail = ByteBuffer.allocate(tailLen).order(ByteOrder.LITTLE_ENDIAN);
            long tailStart = size - tailLen;
            readFully(ch, tail, tailStart);
            tail.flip();

            EocdInfo eocd = locateEocd(ch, tail, tailStart, size);
            byte[] comment = eocd.comment;

            if (eocd.cdOffset < 0 || eocd.cdSize < 0 || eocd.cdOffset + eocd.cdSize > size) {
                throw new IOException("Invalid ZIP central directory bounds in " + zipPath);
            }
            ByteBuffer cdBuf = ByteBuffer.allocate((int) eocd.cdSize).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, cdBuf, eocd.cdOffset);
            cdBuf.flip();

            Map<String, EntryMeta> parsed = parseCentralDirectory(cdBuf, eocd.entryCount, eocd.preamble);
            String archiveKey = PackSliceCache.computeArchiveFingerprint(zipPath, size, comment);
            if (sliceCache != null) {
                sliceCache.registerArchiveIndex(archiveKey, parsed);
            }
            success = true;
            return new PooledZipPackReader(zipPath, ch, size, comment, parsed, sliceCache, archiveKey);
        } finally {
            if (!success) {
                try {
                    ch.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private record EocdInfo(long cdOffset, long cdSize, long preamble, int entryCount, byte[] comment) {}

    private static EocdInfo locateEocd(FileChannel ch, ByteBuffer tail, long tailStart, long fileSize)
            throws IOException {
        int limit = tail.limit();
        for (int pos = limit - 22; pos >= 0; pos--) {
            if (tail.getInt(pos) != SIG_EOCD) {
                continue;
            }
            int count = tail.getShort(pos + 10) & 0xFFFF;
            long cdSize = tail.getInt(pos + 12) & 0xFFFFFFFFL;
            long cdOff = tail.getInt(pos + 16) & 0xFFFFFFFFL;
            int comLen = tail.getShort(pos + 20) & 0xFFFF;
            long eocdFilePos = tailStart + pos;
            if (cdSize <= 0 || cdSize > eocdFilePos) {
                continue;
            }
            // Prefer exact EOCD-anchored CEN (handles HardenedZip v2.1 preambles where realCdOff = eocdFilePos - cdSize).
            long realCdOff = eocdFilePos - cdSize;
            long preamble = realCdOff - cdOff;
            if (preamble >= 0 && hasCenSignature(ch, realCdOff)) {
                byte[] comment = extractEocdComment(tail, pos, comLen, limit);
                return new EocdInfo(realCdOff, cdSize, preamble, count, comment);
            }
            // Fallback for standard/trailing-gap ZIPs where cdOff points directly to SIG_CEN.
            if (cdOff + cdSize <= eocdFilePos && hasCenSignature(ch, cdOff)) {
                byte[] comment = extractEocdComment(tail, pos, comLen, limit);
                return new EocdInfo(cdOff, cdSize, 0L, count, comment);
            }
        }
        throw new IOException("EOCD signature not found");
    }

    private static boolean hasCenSignature(FileChannel ch, long offset) throws IOException {
        ByteBuffer sigCheck = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        readFully(ch, sigCheck, offset);
        sigCheck.flip();
        return sigCheck.remaining() == 4 && sigCheck.getInt(0) == SIG_CEN;
    }

    private static byte[] extractEocdComment(ByteBuffer tail, int eocdRelPos, int comLen, int limit)
            throws IOException {
        int afterEocd = eocdRelPos + 22;
        int avail = Math.max(0, limit - afterEocd);
        if (comLen > 0 && avail < comLen) {
            throw new IOException("Truncated EOCD comment: declared " + comLen + ", available " + avail);
        }
        int take = comLen > 0 ? comLen : avail;
        byte[] comment = new byte[take];
        if (take > 0) {
            ByteBuffer dup = tail.duplicate();
            dup.position(afterEocd);
            dup.get(comment, 0, take);
        }
        return comment;
    }

    private static Map<String, EntryMeta> parseCentralDirectory(ByteBuffer cd, int expectedCount, long preamble)
            throws IOException {
        Map<String, EntryMeta> map = new LinkedHashMap<>(Math.max(16, expectedCount));
        int parsedCount = 0;
        while (cd.remaining() >= 46) {
            int sig = cd.getInt();
            if (sig != SIG_CEN) {
                throw new IOException("Invalid CEN signature: 0x" + Integer.toHexString(sig));
            }
            cd.position(cd.position() + 6); // verMade, verNeeded, flags
            int method = cd.getShort() & 0xFFFF;
            cd.position(cd.position() + 4); // modTime, modDate
            long crc = cd.getInt() & 0xFFFFFFFFL;
            long compSize = cd.getInt() & 0xFFFFFFFFL;
            long uncompSize = cd.getInt() & 0xFFFFFFFFL;
            int nameLen = cd.getShort() & 0xFFFF;
            int extraLen = cd.getShort() & 0xFFFF;
            int commentLen = cd.getShort() & 0xFFFF;
            cd.position(cd.position() + 8); // diskStart, intAttr, extAttr
            long localOffset = (cd.getInt() & 0xFFFFFFFFL) + preamble;

            if (cd.remaining() < nameLen + extraLen + commentLen) {
                throw new IOException("Truncated CEN entry");
            }
            byte[] nameBytes = new byte[nameLen];
            cd.get(nameBytes);
            cd.position(cd.position() + extraLen + commentLen);

            parsedCount++;
            String name = new String(nameBytes, StandardCharsets.UTF_8);
            if (!name.endsWith("/") && compSize >= 0 && uncompSize >= 0 && uncompSize <= 256L * 1024L * 1024L) {
                map.put(name, new EntryMeta(name, method, crc, compSize, uncompSize, localOffset));
            }
        }
        if (cd.hasRemaining()) {
            throw new IOException("Truncated central directory (remaining=" + cd.remaining() + ")");
        }
        if (expectedCount != 0xFFFF && parsedCount != expectedCount) {
            throw new IOException(
                    "Central directory entry count mismatch: expected " + expectedCount + ", got " + parsedCount);
        }
        return map;
    }

    public boolean contains(String name) {
        return entries.containsKey(name);
    }

    public EntryMeta meta(String name) {
        return entries.get(name);
    }

    public Set<String> entryNames() {
        return entries.keySet();
    }

    public Collection<EntryMeta> allEntries() {
        return entries.values();
    }

    /** Returns a defensive copy of the raw EOCD comment bytes (e.g. {@code CRP2} 64-byte watermark). */
    public byte[] eocdComment() {
        return eocdComment.clone();
    }

    public String packArchiveKey() {
        return packArchiveKey;
    }

    public Path zipPath() {
        return zipPath;
    }

    public boolean isClosed() {
        return closed;
    }

    public InputStream openStream(String name) throws IOException {
        byte[] data = readBytes(name);
        return data == null ? null : new ByteArrayInputStream(data);
    }

    public byte[] readBytes(String name) throws IOException {
        if (closed) {
            throw new IOException("Reader closed");
        }
        EntryMeta meta = entries.get(name);
        if (meta == null) {
            return null;
        }
        if (sliceCache != null) {
            byte[] cached = sliceCache.getSlice(packArchiveKey, meta);
            if (cached != null) {
                return cached;
            }
        }
        byte[] decoded = readAndDecodeEntry(meta);
        if (sliceCache != null && decoded.length > 0 && decoded.length <= 4 * 1024 * 1024) {
            sliceCache.putSlice(packArchiveKey, meta, decoded);
        }
        return decoded;
    }

    private byte[] readAndDecodeEntry(EntryMeta meta) throws IOException {
        ByteBuffer lfh = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        readFully(channel, lfh, meta.localHeaderOffset());
        lfh.flip();
        if (lfh.remaining() < 30 || lfh.getInt(0) != SIG_LOC) {
            throw new IOException("Invalid LFH signature for " + meta.name());
        }
        int lfhNameLen = lfh.getShort(26) & 0xFFFF;
        int lfhExtraLen = lfh.getShort(28) & 0xFFFF;
        long dataOffset = meta.localHeaderOffset() + 30L + lfhNameLen + lfhExtraLen;
        long compSize = meta.compressedSize();
        if (dataOffset + compSize > fileSize) {
            throw new IOException("Entry exceeds file bounds: " + meta.name());
        }

        if (meta.method() == METHOD_STORED) {
            if (compSize > Integer.MAX_VALUE) {
                throw new IOException("Entry too large: " + meta.name());
            }
            if (meta.uncompressedSize() > 0 && compSize != meta.uncompressedSize()) {
                throw new IOException("Stored entry size mismatch for " + meta.name());
            }
            byte[] out = new byte[(int) compSize];
            ByteBuffer dst = ByteBuffer.wrap(out);
            readFully(channel, dst, dataOffset);
            return out;
        }

        if (meta.method() != METHOD_DEFLATED) {
            throw new IOException("Unsupported compression method " + meta.method() + " for " + meta.name());
        }

        PoolSlot slot = acquireSlot();
        try {
            slot.inflater.reset();
            int expectedOut = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, meta.uncompressedSize()));
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(256, expectedOut));
            long remaining = compSize;
            long pos = dataOffset;

            while (remaining > 0 || !slot.inflater.finished()) {
                if (slot.inflater.needsInput()) {
                    if (remaining <= 0) {
                        break;
                    }
                    int toRead = (int) Math.min(slot.inBuf.length, remaining);
                    ByteBuffer inBb = ByteBuffer.wrap(slot.inBuf, 0, toRead);
                    readFully(channel, inBb, pos);
                    pos += toRead;
                    remaining -= toRead;
                    slot.inflater.setInput(slot.inBuf, 0, toRead);
                }
                int count = slot.inflater.inflate(slot.outBuf);
                if (count > 0) {
                    baos.write(slot.outBuf, 0, count);
                } else if (slot.inflater.finished()) {
                    break;
                } else if (slot.inflater.needsDictionary()) {
                    throw new IOException("Encrypted or preset-dictionary deflate stream unsupported for " + meta.name());
                } else if (remaining <= 0 && slot.inflater.needsInput()) {
                    break;
                }
            }
            if (!slot.inflater.finished()) {
                throw new IOException("Truncated deflate stream for " + meta.name());
            }
            byte[] out = baos.toByteArray();
            if (meta.uncompressedSize() > 0 && out.length != meta.uncompressedSize()) {
                throw new IOException("Deflated size mismatch for " + meta.name());
            }
            return out;
        } catch (DataFormatException e) {
            throw new IOException("Corrupt deflate stream for " + meta.name(), e);
        } finally {
            releaseSlot(slot);
        }
    }

    private PoolSlot acquireSlot() {
        PoolSlot slot = pool.poll();
        return slot != null ? slot : new PoolSlot();
    }

    private void releaseSlot(PoolSlot slot) {
        slot.inflater.reset();
        pool.offer(slot);
    }

    private static void readFully(FileChannel ch, ByteBuffer dst, long offset) throws IOException {
        long pos = offset;
        while (dst.hasRemaining()) {
            int n = ch.read(dst, pos);
            if (n < 0) {
                throw new IOException("Unexpected EOF at offset " + pos);
            }
            pos += n;
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        PoolSlot slot;
        while ((slot = pool.poll()) != null) {
            slot.inflater.end();
        }
        channel.close();
    }
}
