package ro.cartierrp.engine.mixin;

import com.google.common.collect.Sets;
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
                return bridge.crpengine$getPooledReader();
            }
        } catch (Throwable ignored) {
        }
        return null;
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
            cir.setReturnValue(() -> reader.openStream(fullPath));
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
        Set<String> out = Sets.newHashSet();
        String prefix = this.addPrefix(type.getDirectory() + "/");
        for (String name : reader.entryNames()) {
            String ns = FilePackResources.extractNamespace(prefix, name);
            if (!ns.isEmpty() && Identifier.isValidNamespace(ns)) {
                out.add(ns);
            }
        }
        cir.setReturnValue(out);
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
                output.accept(id, () -> reader.openStream(name));
            }
        }
        ci.cancel();
    }
}
