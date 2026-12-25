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

    @Override
    public PooledZipPackReader crpengine$getPooledReader() {
        if (crpengine$pooledFailed) {
            return null;
        }
        if (crpengine$pooled == null && this.file != null) {
            try {
                crpengine$pooled = PackReaderRegistry.acquire(this.file.toPath());
            } catch (IOException e) {
                crpengine$pooledFailed = true;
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
        if (crpengine$pooled != null && this.file != null) {
            PackReaderRegistry.release(this.file.toPath());
            crpengine$pooled = null;
        }
    }
}
