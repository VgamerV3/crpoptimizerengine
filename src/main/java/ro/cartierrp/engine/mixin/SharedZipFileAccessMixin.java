package ro.cartierrp.engine.mixin;

import java.io.File;
import java.io.IOException;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ro.cartierrp.engine.CrpEngineClient;
import ro.cartierrp.engine.pack.PackReaderRegistry;
import ro.cartierrp.engine.pack.PooledZipPackReader;
import ro.cartierrp.engine.pack.SharedZipFileAccessBridge;

@Mixin(targets = "net.minecraft.server.packs.FilePackResources$SharedZipFileAccess")
public abstract class SharedZipFileAccessMixin implements SharedZipFileAccessBridge {
    @Shadow
    @Final
    File file;

    @Unique
    private PooledZipPackReader crpengine$pooled;

    @Unique
    private boolean crpengine$pooledFailed;

    @Unique
    private boolean crpengine$released;

    @Override
    public PooledZipPackReader crpengine$getPooledReader() {
        if (crpengine$pooledFailed || crpengine$released) {
            return null;
        }
        if (crpengine$pooled == null && this.file != null) {
            try {
                crpengine$pooled = PackReaderRegistry.acquire(this.file.toPath());
            } catch (IOException e) {
                crpengine$pooledFailed = true;
                CrpEngineClient.LOGGER.warn(
                        "Falling back to vanilla ZipFile for pack {}: {}", this.file, e.toString());
            }
        }
        return crpengine$pooled;
    }

    @Override
    public File crpengine$getFile() {
        return this.file;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void crpengine$onClose(CallbackInfo ci) {
        if (crpengine$released) {
            return;
        }
        crpengine$released = true;
        PooledZipPackReader reader = crpengine$pooled;
        crpengine$pooled = null;
        if (reader != null && this.file != null) {
            PackReaderRegistry.release(this.file.toPath(), reader);
        }
    }
}
