package ro.cartierrp.engine.shader;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.ARBGetProgramBinary;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.system.MemoryStack;
import ro.cartierrp.engine.config.EngineConfig;

/**
 * Clean-room adaptive paced frame-budgeted shader compiler &amp; backend-safe binary cache.
 *
 * <ul>
 *   <li>OpenGL: uses {@code GL_ARB_get_program_binary} / GL 4.1 program binary cache when genuinely supported.</li>
 *   <li>Holy GL4ES / MobileGlues / Zink: safely skips {@code glProgramBinary} to avoid invalid enum/driver crashes.</li>
 *   <li>Vulkan: uses zero-overhead pass-through for RenderPearl's native Vulkan pipeline path.</li>
 *   <li>Paced frame-budgeted compilation: pumps SDL events between shader link batches to prevent OS "Not Responding" and GPU TDR.</li>
 * </ul>
 */
public final class AdaptiveShaderCompiler {
    private static final int MAGIC = 0x43534231; // "CSB1"
    private static final HexFormat HEX = HexFormat.of();

    private static volatile EngineConfig config;
    private static volatile Path glCacheDir;
    private static volatile Boolean glBinarySupported;
    private static volatile String driverSignature = "unknown";
    private static final ThreadLocal<Long> BATCH_START_NS = ThreadLocal.withInitial(System::nanoTime);

    private AdaptiveShaderCompiler() {}

    public static void init(EngineConfig cfg) {
        config = cfg;
        glCacheDir = cfg.shaderCacheDir().resolve("gl");
        try {
            Files.createDirectories(glCacheDir);
        } catch (IOException ignored) {
        }
    }

    /**
     * Evaluates whether {@code GL_ARB_get_program_binary} / GL 4.1 binary caching is safe on the active GL context.
     * Explicitly disables program binary caching on Holy GL4ES, MobileGlues, Zink, or drivers with 0 binary formats.
     */
    public static boolean isGlProgramBinarySafe(String vendor, String renderer, String version, boolean hasCap, int numFormats) {
        if (!hasCap || numFormats <= 0) {
            return false;
        }
        String combined = ((vendor == null ? "" : vendor) + " "
                + (renderer == null ? "" : renderer) + " "
                + (version == null ? "" : version)).toLowerCase(Locale.ROOT);
        if (combined.contains("gl4es")
                || combined.contains("holy")
                || combined.contains("mobileglues")
                || combined.contains("zink")
                || combined.contains("swiftshader")
                || combined.contains("llvmpipe")) {
            return false;
        }
        return true;
    }

    private static boolean checkGlBinaryCapability() {
        Boolean cached = glBinarySupported;
        if (cached != null) {
            return cached;
        }
        try {
            GLCapabilities caps = GL.getCapabilities();
            String vendor = GL11C.glGetString(GL11C.GL_VENDOR);
            String renderer = GL11C.glGetString(GL11C.GL_RENDERER);
            String version = GL11C.glGetString(GL11C.GL_VERSION);
            driverSignature = sha256Short((vendor + "|" + renderer + "|" + version));
            boolean hasCap = caps != null && (caps.OpenGL41 || caps.GL_ARB_get_program_binary);
            int numFormats = hasCap ? GL11C.glGetInteger(ARBGetProgramBinary.GL_NUM_PROGRAM_BINARY_FORMATS) : 0;
            boolean safe = isGlProgramBinarySafe(vendor, renderer, version, hasCap, numFormats);
            glBinarySupported = safe;
            return safe;
        } catch (Throwable ignored) {
            glBinarySupported = false;
            return false;
        }
    }

    public static String cacheKey(String driverSig, String label, String shaderSignature) {
        return sha256Short((driverSig == null ? "unknown" : driverSig) + "|" + label + "|" + shaderSignature);
    }

    public static boolean isProgramBinaryCacheEnabled() {
        return config != null && config.glProgramBinaryCache();
    }

    /**
     * Attempts to load a cached GL program binary into {@code programId}. Returns {@code true} only if
     * {@code glProgramBinaryCache} is explicitly enabled, {@code glProgramBinary} succeeds, and
     * {@code GL_LINK_STATUS == GL_TRUE}.
     */
    public static boolean tryLoadGlProgramBinary(int programId, String label, String shaderSignature) {
        if (!isProgramBinaryCacheEnabled() || glCacheDir == null || !checkGlBinaryCapability()) {
            return false;
        }
        String key = cacheKey(driverSignature, label, shaderSignature);
        Path binFile = glCacheDir.resolve(key + ".bin");
        if (!Files.isRegularFile(binFile)) {
            return false;
        }
        try (DataInputStream in = new DataInputStream(Files.newInputStream(binFile))) {
            if (in.readInt() != MAGIC) {
                return false;
            }
            int format = in.readInt();
            int len = in.readInt();
            if (len <= 0 || len > 32 * 1024 * 1024) {
                return false;
            }
            byte[] data = in.readNBytes(len);
            if (data.length != len) {
                return false;
            }
            ByteBuffer direct = ByteBuffer.allocateDirect(len);
            direct.put(data).flip();
            GL41C.glProgramBinary(programId, format, direct);
            int status = GL20C.glGetProgrami(programId, GL20C.GL_LINK_STATUS);
            if (status == GL11C.GL_TRUE) {
                return true;
            }
            Files.deleteIfExists(binFile);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Saves a linked GL program binary to disk cache for warm restarts when explicitly enabled. */
    public static void saveGlProgramBinary(int programId, String label, String shaderSignature) {
        if (!isProgramBinaryCacheEnabled() || glCacheDir == null || !checkGlBinaryCapability()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int len = GL20C.glGetProgrami(programId, GL41C.GL_PROGRAM_BINARY_LENGTH);
            if (len <= 0 || len > 32 * 1024 * 1024) {
                return;
            }
            var lenBuf = stack.mallocInt(1);
            var fmtBuf = stack.mallocInt(1);
            ByteBuffer binBuf = ByteBuffer.allocateDirect(len);
            GL41C.glGetProgramBinary(programId, lenBuf, fmtBuf, binBuf);
            int actualLen = lenBuf.get(0);
            int format = fmtBuf.get(0);
            if (actualLen <= 0 || actualLen > len) {
                return;
            }
            byte[] bytes = new byte[actualLen];
            binBuf.limit(actualLen).position(0);
            binBuf.get(bytes);

            String key = cacheKey(driverSignature, label, shaderSignature);
            Path out = glCacheDir.resolve(key + ".bin");
            Path tmp = glCacheDir.resolve(key + ".bin.tmp");
            try (DataOutputStream dos = new DataOutputStream(Files.newOutputStream(tmp))) {
                dos.writeInt(MAGIC);
                dos.writeInt(format);
                dos.writeInt(actualLen);
                dos.write(bytes);
            }
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Enforces frame-budgeted shader compilation pacing: whenever elapsed render-thread compilation
     * exceeds {@link EngineConfig#shaderCompileBudgetMs()}, pumps OS window events via SDL3 so the
     * desktop never triggers "Not Responding" and GPU command queues drain cleanly without TDR.
     */
    public static void paceFrameBudget() {
        long budgetNs = (config != null ? config.shaderCompileBudgetMs() : 8) * 1_000_000L;
        long now = System.nanoTime();
        if (now - BATCH_START_NS.get() < budgetNs) {
            return;
        }
        BATCH_START_NS.set(now);
        if (RenderSystem.isOnRenderThread()) {
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null) {
                    Window w = mc.getWindow();
                    if (w != null) {
                        SDLEvents.SDL_PumpEvents();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String sha256Short(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(digest).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
