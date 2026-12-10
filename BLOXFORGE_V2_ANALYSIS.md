# BloxForge v2 analysis (low-end phone focus)

Based on a **static read** of `rxbl-eng-dec-10-2026-2-44-03-am.zip`. Nothing was compiled or run on a device, so frame rates and memory numbers are unmeasured. File names and line numbers are approximate. "Verified" means I read the code path. "Check" means plausible but needs a quick test.

## What improved since the first version

The agent followed the earlier plan well. These are in place and should be left alone:

- Luau runtime split into focused files, server/client contexts, unimplemented-API diagnostics
- Real `Motor6D` rigs from `CharacterRigBuilder` instead of a stub character
- Parallel, prioritized asset loading with retry, batching and a negative cache
- Sim on its own thread, `SpatialPartIndex` culling, instancing, API-dump-driven schema
- Credential encryption, many tests, lazy per-instance maps (`RbxInstance` is now compact)

## 1. Why models look blocky

There are three separate causes. The content folder only fixes the first.

### 1a. Avatar parts are plain blocks (Verified)
`CharacterRigBuilder.makePart()` (~line 477) creates every limb as class `Part` with `PartShape.Block` and no mesh. This applies to R6 and to all 15 R15 parts (`UpperTorso`, `LeftHand`, `LeftFoot`, and so on). Real Roblox uses meshes for these. So the default avatar and every cloned NPC rig will look like stacked boxes no matter how well assets load.
**Fix:** use the real body meshes from the Roblox content folder. Fall back to blocks only when a mesh isn't found.

### 1b. Any mesh that is not loaded silently renders as a box (Verified)
`RbxGLRenderer.resolvePartGeometryFull()` (~line 1225): if `assetMgr.decodedMeshes[id]` is missing, it returns `meshLibrary.meshFor(part.shape)` scaled to `part.size`, which is a plain block for MeshParts. There is no log, no placeholder and no marker.
Unions behave the same way: with no CSG data they fall back to `unionFallbackChildren` primitives.

### 1c. A temporary failure can become a permanent one (Verified bug)
- `RbxAssetManager.decodeAndStore()` (~line 928) wraps decoding in `catch (_: Throwable)`. That includes `OutOfMemoryError`. It returns `false`.
- The callers then call `recordPermanentFailure(assetId, "Decode failed")`. That writes to the **on-disk negative cache with a 24-hour TTL** (`NegativeAssetCache.DEFAULT_PERM_TTL_MS`).
- With 8 parallel decodes (`DEFAULT_CONCURRENCY = 8`) on a low-memory phone, OOMs are likely. Each one hides a perfectly good, already-downloaded asset, and it **stays hidden after you restart the app**.
- The mesh path has the same shape: if `decodeFileMesh` returns null, the bytes are tried as a bitmap, fail, and are marked "Decode failed".

**Fix:** classify OOM as transient (no negative-cache entry), and log the real reason for unsupported formats (for example, the mesh `version` header).

### 1d. Downloads are almost certainly unauthenticated (Verified in code, likely the biggest cause)
- **Roblox now requires authentication for asset downloads.** A Roblox announcement says that since April 2, 2025, asset-delivery requests without authentication return 401. Some old requests still slip through.
- **The app has no way to enter credentials.** `PlaceRepository` stores an encrypted `robloxCookie` and `openCloudApiKey`, and `RbxAssetManager` can send them, but **no screen writes them**. The only text fields in the UI are library search, chat and in-game TextBoxes. With no credentials, nearly every mesh and texture request goes out unauthenticated and fails with "HTTP 401 (no auth)". Every MeshPart then renders as a block.
- **Wrong host for API keys.** The app only talks to `assetdelivery.roblox.com/v1/...` and sends `x-api-key` there. The current API-key endpoint is `apis.roblox.com/asset-delivery-api/v1/assetId/<id>`, which returns JSON with a `location` that is then downloaded. The app never uses it, so an API key alone would not work. A cookie on the legacy host is still reported to work, but a cookie is account-level access and should be treated like a password.
- **Private and moderated assets** can only be downloaded by their owner (or someone with the legacy permissions), so some will stay blocks whatever you do. The existing local-import feature is the only route for those.
- **Decal ids need an extra hop.** A texture id can point to a Decal asset whose file is a small wrapper naming the real image id. The app never follows that hop, so such textures fail as "Decode failed". Community scripts handle it by reading the id out of the downloaded wrapper.
- **The content folder cannot fix any of this.** It only holds Roblox's built-in files, not map-specific assets.

**Fix:** add a credentials screen with a "Test connection" button, use the new endpoint when an API key is set, skip the pointless request flood when no credentials exist, and follow the Decal hop. See Task 0 in the prompt.

## 2. Likely crash causes

| Risk | Where | Status |
|---|---|---|
| Render thread iterates live trees that scripts can modify (`getDescendants()` on ViewportFrames, `part.children.any { ... "Bone" }`) | `RbxRendererTargets.kt` ~542, `RenderBatchingAndLighting.kt` ~122 | Verified code path; the actual crash is a Check |
| Snapshot lists are new each tick but the elements are **live `RbxInstance` objects**, so the render thread reads fields while the sim thread writes them (no `@Volatile`, no copies). The README's "lock-free double-buffered snapshot" is only partly true | `RenderSnapshot` in `EngineTypes.kt` | Verified |
| Sim loop catches every `Throwable` and ignores it, including OOM, with no log | `EngineController.kt` ~252 | Verified |
| `decodeAndStore` swallows OOM the same way | `RbxAssetManager.kt` ~972 | Verified |
| Memory budgets at default HIGH: bitmaps 96 MB + prepared textures 96 MB + GL textures 128 MB, plus unbounded `decodedMeshes`. `largeHeap=true` only hides the limit | `RbxAssetManager.kt` ~1091, `RbxRendererTargets.kt` ~105 | Verified numbers; actual OOM is a Check |
| No `onTrimMemory`, `memoryClass` or `isLowRamDevice` handling anywhere | whole project | Verified |
| No crash capture: no `UncaughtExceptionHandler` and only 2 `Log` calls in the whole project. Crashes and misses leave no trace you can hand to the AI | whole project | Verified |

The last row matters most for your workflow. Until crashes leave a readable report, the AI is guessing.

## 3. Performance on a low-end phone

1. **The default is HIGH quality** (`EngineController.kt` ~52: `if (initialShadows) HIGH else LOW`, and the saved setting defaults to shadows on). There is no device probing, so a weak phone starts on shadows, studs, 1024px textures and an 1800-stud draw distance.
2. **Quality tiers cover too little.** They change texture size, shadows on/off, studs and the far plane. They do not gate:
   - post-processing (a full-resolution FBO whenever the place has Bloom or DepthOfField, `RbxGLRenderer.kt` ~286)
   - shadow-map size (fixed 1024)
   - render resolution (none), frame rate (continuous rendering), dynamic light count
3. **Texture preparation is expensive.** Every texture of 128px or more goes through a **pure-Kotlin ETC2 block compressor** plus a CPU mip chain, on up to 8 worker threads (`AssetCacheAndCompression.kt`, `decodeAndStore`). On a weak CPU that costs far more time and memory pressure than it saves. The output is held in memory only, so it is redone every launch, and both the bitmap and the prepared copy are kept (double memory). Bitmaps are always decoded as `ARGB_8888`.
4. **No interpolation between sim snapshots.** The sim sleeps to 60 Hz while the display refreshes independently, so motion judders even when FPS is fine. Interpolating just the avatar and camera between the last two snapshots is cheap.
5. **Per-frame waste:** `part.children.any { ... }` runs per part in the batching decision. Audio occlusion calls `LuauTweenHelper.raycast` per audible sound (check how often).
6. **Check:** whether terrain chunk meshing (`terrainEngine.getChunkMeshes()` is called in the renderer) happens on the GL thread. If so, it stalls the first frames.
7. **Check:** one thread runs physics, scripts, audio and snapshot capture. The existing phase timers (`physicsMs`, `luauMs`, `audioMs`, `snapMs`) should show which one dominates on your phone.

## 4. Plan, in priority order

0. **Credentials and download endpoint** (see 1d). Likely the single biggest fix for blocky maps.
1. **Diagnostics first.** Crash log file and a small in-app diagnostic ring buffer, shareable from the Library screen. Everything else gets easier once real stack traces exist.
2. **Correctness bugs.** OOM is transient, never negative-cached. Stop swallowing `Throwable` silently. Log the first few occurrences of each exception.
3. **Content import** (see below), then **avatar meshes** from it.
4. **Low-end profile.** One `MemoryProfile` from `memoryClass` / `isLowRamDevice` / total RAM sets the default tier, cache budgets and download concurrency. LOW tier also turns off post-FX, uses a reduced render resolution (`SurfaceHolder.setFixedSize`, essentially free) and caps FPS. Add `onTrimMemory`.
5. **Thread-safety** of render reads: cache the bone flag, prebuild the ViewportFrame part list on the sim thread, and catch-and-log around the GL frame so one bad frame does not kill the app.
6. **Texture path.** Turn the ETC2 compressor off by default, use `glGenerateMipmap`, decode opaque textures as `RGB_565` on LOW, and lower concurrency on low-RAM phones.
7. **Interpolate** avatar and camera between snapshots.

## 5. Importing the Roblox content folder "as a whole"

**Do not embed it in the APK.** It is probably hundreds of MB. That slows every install and update on a weak phone, and Roblox's terms restrict redistributing its client files (I am not a lawyer; keeping it private on your own device is the safer position).

**Recommended: one-time import of a single ZIP, read lazily.**
- On your PC, zip the `content` folder. In the app, tap "Import Roblox content" and pick the zip. The app copies that **one file** into its private storage with a progress bar. Copying thousands of small files through Android's folder picker is very slow, which is why a single file is better.
- The app keeps the zip and reads entries on demand with random access. Nothing is unpacked up front and nothing extra stays in RAM. Files that need a real path (fonts, sounds) are extracted on demand into a small cache.
- Also support a plain folder for the adb route: `adb push content /sdcard/Android/data/com.aistudio.bloxforge.rbxlxr/files/`.
- Both feed one resolver for `rbxasset://` paths, with case-insensitive matching.

**What it fixes:** the avatar meshes (if the folder has them), default face, particle textures, fonts, sky sun/moon. In your two maps those `rbxasset://` references currently resolve to nothing, because the code only recognizes `rbxassetid://` and `?id=`.

**What it does not fix:** map-specific MeshParts that come from Roblox's servers (section 1d).

## 6. Deliberately not recommended (too much for a low-end phone)

- Full deep-copy render snapshots of every part
- Replacing the interpreter, a JIT, or a GPU-driven renderer
- Clustered/tiled lighting upgrades, higher shadow resolutions, more post-processing
- Vulkan, BC7/ASTC encoders, or a full Roblox-parity material system
- Running the whole content folder through decoders at import time

## 7. Limits of this analysis

Static read only. I did not build the project, run the tests, profile, or see the app's output. Treat the crash list as a ranked set of suspects, and let the new crash log confirm them.
