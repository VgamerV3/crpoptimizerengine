package ro.cartierrp.engine.pack;

import java.io.File;

/**
 * Bridge interface implemented via mixin on {@code FilePackResources$SharedZipFileAccess}.
 */
public interface SharedZipFileAccessBridge {
    PooledZipPackReader crpengine$getPooledReader();

    File crpengine$getFile();
}
