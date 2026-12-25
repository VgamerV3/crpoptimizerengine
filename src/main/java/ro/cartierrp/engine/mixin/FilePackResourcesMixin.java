package ro.cartierrp.engine.mixin;

import com.google.common.collect.Sets;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Set;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ro.cartierrp.engine.CrpEngineClient;
import ro.cartierrp.engine.pack.PooledZipPackReader;
import ro.cartierrp.engine.pack.SharedZipFileAccessBridge;

@Mixin(FilePackResources.class)
public abstract class FilePackResourcesMixin {
    @Unique
    private static final Field CRPE_ZIP_ACCESS_FIELD = crpengine$resolveZipAccessField();

    @Shadow
    protected abstract String addPrefix(String path);

    @Unique
    private static Field crpengine$resolveZipAccessField() {
        try {
            Field f = FilePackResources.class.getDeclaredField("zipFileAccess");
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    @Unique
    private PooledZipPackReader crpengine$reader() {
        if (CRPE_ZIP_ACCESS_FIELD == null) {
            return null;
        }
        try {
            Object access = CRPE_ZIP_ACCESS_FIELD.get(this);
            if (access instanceof SharedZipFileAccessBridge bridge) {
                PooledZipPackReader r = bridge.crpengine$getPooledReader();
                return (r != null && !r.isClosed()) ? r : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Unique
    private java.io.File crpengine$file() {
        if (CRPE_ZIP_ACCESS_FIELD == null) {
            return null;
        }
        try {
            Object access = CRPE_ZIP_ACCESS_FIELD.get(this);
            if (access instanceof SharedZipFileAccessBridge bridge) {
                return bridge.crpengine$getFile();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Unique
    private InputStream crpengine$openFallback(String fullPath, PooledZipPackReader reader, IOException cause)
            throws IOException {
        java.io.File f = crpengine$file();
        CrpEngineClient.LOGGER.warn(
                "Pooled reader error on {} ({}), falling back to ZipFile for {}",
                f,
                cause.toString(),
                fullPath);
        if (f != null) {
            try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f)) {
                java.util.zip.ZipEntry ze = zf.getEntry(fullPath);
                if (ze == null) {
                    throw cause;
                }
                try (InputStream in = zf.getInputStream(ze)) {
                    return new java.io.ByteArrayInputStream(in.readAllBytes());
                }
            }
        }
        throw cause;
    }

    @Inject(
            method = "getResource(Ljava/lang/String;)Lnet/minecraft/server/packs/resources/IoSupplier;",
            at = @At("HEAD"),
            cancellable = true)
    private void crpengine$getResourcePooled(String path, CallbackInfoReturnable<IoSupplier<InputStream>> cir) {
        PooledZipPackReader reader = crpengine$reader();
        if (reader == null) {
            return;
        }
        String fullPath = this.addPrefix(path);
        if (reader.contains(fullPath)) {
            cir.setReturnValue(() -> {
                try {
                    return reader.openStream(fullPath);
                } catch (IOException e) {
                    return crpengine$openFallback(fullPath, reader, e);
                }
            });
        } else {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "getNamespaces", at = @At("HEAD"), cancellable = true)
    private void crpengine$getNamespacesPooled(PackType type, CallbackInfoReturnable<Set<String>> cir) {
        PooledZipPackReader reader = crpengine$reader();
        if (reader == null) {
            return;
        }
        try {
            Set<String> out = Sets.newHashSet();
            String prefix = this.addPrefix(type.getDirectory() + "/");
            for (String name : reader.entryNames()) {
                String ns = FilePackResources.extractNamespace(prefix, name);
                if (!ns.isEmpty() && Identifier.isValidNamespace(ns)) {
                    out.add(ns);
                }
            }
            cir.setReturnValue(out);
        } catch (Throwable t) {
            CrpEngineClient.LOGGER.warn("Pooled getNamespaces failed, falling back to vanilla: {}", t.toString());
        }
    }

    @Inject(method = "listResources", at = @At("HEAD"), cancellable = true)
    private void crpengine$listResourcesPooled(
            PackType type,
            String namespace,
            String directory,
            PackResources.ResourceOutput output,
            CallbackInfo ci) {
        PooledZipPackReader reader = crpengine$reader();
        if (reader == null) {
            return;
        }
        try {
            String rootPrefix = this.addPrefix(type.getDirectory() + "/" + namespace + "/");
            String normalizedDir = directory == null ? "" : directory.replaceAll("^/+|/+$", "");
            String searchPrefix = normalizedDir.isEmpty() ? rootPrefix : rootPrefix + normalizedDir + "/";
            for (String name : reader.entryNames()) {
                if (!name.startsWith(searchPrefix) || name.endsWith("/")) {
                    continue;
                }
                String rel = name.substring(rootPrefix.length());
                Identifier id = Identifier.tryBuild(namespace, rel);
                if (id != null) {
                    output.accept(id, () -> {
                        try {
                            return reader.openStream(name);
                        } catch (IOException e) {
                            return crpengine$openFallback(name, reader, e);
                        }
                    });
                }
            }
            ci.cancel();
        } catch (Throwable t) {
            CrpEngineClient.LOGGER.warn("Pooled listResources failed, falling back to vanilla: {}", t.toString());
        }
    }
}
