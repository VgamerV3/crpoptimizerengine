# CRP Optimizer Engine (`crpoptimizerengine`)

Clean-room Fabric client performance mod for **Minecraft Java 26.3** used by **Cartier RP** across desktop (`CRP-Optimizer` on Windows and Linux) and mobile (`crp-optimizer-android` for MJ Launcher, PojavLauncher, and ZalithLauncher).

This mod replaces the legacy `crppackoptimizer` mod and the earlier `crpengine` name. It declares `breaks` for both `crppackoptimizer` and `crpengine` in `fabric.mod.json` so Fabric prevents double-loading older versions side by side.

## Clean-Room Guarantee

- Zero bundled Cartier RP resource pack files (`assets/minecraft/`, `assets/crp*`, `assets/nexo/`, `pack.mcmeta`, `pack.png`).
- Verified by unit tests and strict SHA-256 / archive inspection in both desktop `CRP-Optimizer` and `crp-optimizer-android` before injection.
- Server packs continue to load directly from Cartier RP servers at runtime, keeping full compatibility with `crpresourcepacksecurity` (`HardenedZip` v2.1 EOCD watermarks and shifted local header offsets).

## What It Does

- **Pooled Zero-Copy ZIP Reader (`PooledZipPackReader`)**: keeps a shared archive index per pack, handles `HardenedZip` v2.1 preamble offsets, decoy disk numbers, and trailing watermarks without throwing away valid slices.
- **Disk Slice Cache (`PackSliceCache`)**: caches verified asset slices keyed by content hash so switching between Lobby and Main skips redundant decompression.
- **Streaming Atlas Stitcher (`StreamingAtlasStitcher`)**: bounds worker concurrency and off-heap band buffers, enforces optional `maxAtlasSize` (4096x4096 with 1 worker in mobile low-RAM mode, uncapped on desktop).
- **Model Interner (`ModelInterner`)**: deduplicates repeated `Identifier`, vector, and material allocations during model baking and clears transient tables cleanly once reload finishes.
- **Adaptive Shader Compiler (`AdaptiveShaderCompiler`)**: paces shader compile bursts per frame and caches OpenGL program binaries only on known-safe desktop drivers (automatically skipped on Holy GL4ES, MobileGlues, and Zink).
- **Netty Pack-Reload Keepalive (`PackReloadKeepalive`)**: answers server `KeepAlive` packets immediately during heavy resource pack reloads so players do not time out waiting for textures and shaders to finish.
- **Runtime Culling and LOD (`RuntimeOptimizer`)**: distance culls distant display entities and particles, throttles skeletal animation re-evaluations far away, pools Font scratch buffers, and supports `streamerMode` Dynamic FPS suppression for OBS capture.
- **Optional Attestation Hook (`AttestationHook`)**: sends a bonus `device_id` trust response only when the server explicitly challenges `cartier:engine_attest`. Vanilla 26.3 clients remain 100% supported.

## Requirements

- Minecraft Java **26.3**
- Fabric Loader **0.20.1** or newer
- Java **25**
- Fabric API (`0.170.0+26.3`)

## Configuration

Configuration lives at `<minecraft>/config/crpoptimizerengine.json`. On first run, if `config/crpoptimizerengine.json` is missing, the mod checks legacy `config/crpengine.json` and `config/crppackoptimizer.json` (for `streamerMode`), imports those values, and writes the new file.

| Key | Type | Default | Notes |
| --- | --- | --- | --- |
| `mobileLowRamMode` | boolean | `false` | Enables strict low-RAM caps (4096 atlas limit, 1 worker, tighter culling). |
| `maxAtlasSize` | int | `0` (desktop) / `4096` (mobile) | Power-of-two atlas limit (`0` = driver default). |
| `workerThreads` | int | auto | `1` on mobile or low RAM (<= 4.5 GB), `2-4` on desktop. |
| `rendererBackend` | string | `"auto"` | Set to `gl4es`, `mobileglues`, or `zink` on Android launchers. |
| `shaderCompileBudgetMs` | int | `8` (desktop) / `4` (mobile) | Per-frame shader compile pacing budget (2-50 ms). |
| `keepaliveIntervalMs` | long | `1500` | Netty flush interval during active pack reload (250-10000 ms). |
| `streamerMode` | boolean | `false` | Keeps background capture smooth when using OBS. |
| `attestationEnabled` | boolean | `true` | Enables optional `cartier:engine_attest` response. |
| `displayCullDistance` | int | `80` (desktop) / `48` (mobile) | Base cull distance for display entities (24-256 blocks). |
| `entityAnimLodDistance` | int | `36` (desktop) / `20` (mobile) | Distance beyond which skeletal animations step at LOD rate. |
| `sliceCacheMaxMb` | long | `512` (desktop) / `256` (mobile) | Maximum disk slice cache size (64-4096 MB). |

### JVM Overrides

System properties take precedence over JSON config:

- `-Dcrp.engine.mobile=true|false`
- `-Dcrp.engine.atlasLimit=4096`
- `-Dcrp.engine.workers=1`
- `-Dcrp.engine.renderer=mobileglues`
- `-Dcrp.engine.streamerMode=true|false`
- `-Dcrp.engine.attestation=true|false`
- `-Dcrp.engine.cacheDir=/custom/path`

## Migrating from `crppackoptimizer` or `crpengine`

Remove any old `crppackoptimizer-*.jar` or `crpengine-*.jar` from `<minecraft>/mods/` and install `crpoptimizerengine-1.0.1+mc26.3.jar`. Both [CRP-Optimizer](https://github.com/VgamerV3/CRP-Optimizer) (desktop) and [crp-optimizer-android](https://github.com/VgamerV3/crp-optimizer-android) perform this replacement automatically during setup.

## Build and Test

```bash
./gradlew clean test build
```

Output JAR: `build/libs/crpoptimizerengine-1.0.1+mc26.3.jar`

Verify no resource pack assets are bundled before publishing:

```bash
jar tf build/libs/crpoptimizerengine-1.0.1+mc26.3.jar | grep -E '^(assets/|pack\.(mcmeta|png))' && echo "FAIL" || echo "OK: clean-room"
```

## Related Repositories

- Desktop Optimizer (Windows and Linux): [VgamerV3/CRP-Optimizer](https://github.com/VgamerV3/CRP-Optimizer)
- Android Optimizer (MJ Launcher, PojavLauncher, ZalithLauncher): [VgamerV3/crp-optimizer-android](https://github.com/VgamerV3/crp-optimizer-android)
- Website and Download Portal: [VgamerV3/cartierrpwebsite](https://github.com/VgamerV3/cartierrpwebsite)

## License

All Rights Reserved. Cartier RP (`https://cartier-rp.com`).
