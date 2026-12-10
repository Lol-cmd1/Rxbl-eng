# Prompt: BloxForge v2 fixes, content import and low-end performance

Copy everything below the line into your AI coding agent, with the project source available. This replaces `PROMPT_ROBLOX_CONTENT_SUPPORT.md`.

---

You are working on **BloxForge**, a private, personal-use Android app (Kotlin, Jetpack Compose, OpenGL ES 3.0) that loads Roblox `.rbxl` / `.rbxlx` places and re-implements the engine around them. Package `com.example.rbx`, application id `com.aistudio.bloxforge.rbxlxr`. Read `BLOXFORGE_V2_ANALYSIS.md` first. It explains every finding below with file names and approximate line numbers. Verify each one in the code before changing it.

## Hard constraints (read these twice)

- **The target device is a low-end phone.** Every change must be cheap in CPU, RAM and battery. **Do not over-engineer.** Prefer the smallest change that fixes the problem. No new heavy dependencies, no rewrites, no new rendering features.
- Never put Roblox content files in the repo, `assets/`, or the APK. They are imported at runtime from the user's device.
- The app must keep working when no content is imported. Every new feature must degrade to current behavior.
- Do file I/O and decoding off the GL and sim threads.
- Keep each task a small, reviewable change. After each task, run `./gradlew :app:testDebugUnitTest` if the environment allows, and say plainly if it does not.
- Add or update tests for each task. Do not delete existing tests to make them pass.

## Order of work

Do the tasks in order, starting with Task 0, because missing credentials very likely explain most of the missing meshes. Report after each one.

### Task 0: Credentials and the asset download endpoint (do first)

> **Detailed version:** `PROMPT_API_KEY_AND_ASSET_STORE.md` expands this task (and Task 6) with the permanent asset store and the "download all assets" feature. If you have that file, follow it instead of the short version below.

**Problem (verify each point in the code):**
- `PlaceRepository` stores `robloxCookie` and `openCloudApiKey` (encrypted) and `RbxAssetManager.configureAuth` uses them, but **no UI writes them**. Search `ui/` for any field that does. With no credentials every request is unauthenticated. Roblox returns 401 for unauthenticated asset-delivery requests (announced for April 2, 2025), so nearly every mesh and texture fails.
- The app only calls the legacy host `https://assetdelivery.roblox.com/v1/...` and sends `x-api-key` there. The current API-key endpoint is `GET https://apis.roblox.com/asset-delivery-api/v1/assetId/<id>` with header `x-api-key`. It returns JSON containing `location`; download that URL with a **second plain request that carries no key and no cookie**.
- The batch call (`/v1/assets/batch` on the legacy host) may be outdated. Roblox's reference lists `/v2/assets/batch`. Check the current docs. If batch fails, fall back to single requests and never treat a failed batch as a permanent failure.
- A texture id can point to a **Decal wrapper** (a small XML/rbxm file naming the real image id, usually as `...id=<digits>`). The app never follows it, so those textures fail as "Decode failed".

**Do:**
1. **Credentials UI** in the Library settings: two masked fields (API key, cookie) with Save and Clear, plus a short note that the cookie gives account access and an API key is preferred. Keep the existing encryption. Never log or display the values.
2. **"Test connection"** button: fetch one well-known public asset and show a plain result: OK / 401 no or invalid credentials / 403 no permission / network error.
3. **`RbxAssetManager`:** if an API key is set, use the new endpoint (two-step, as above). If only a cookie is set, keep the legacy single-asset path. Stop sending `x-api-key` to the legacy host. Make the new base URL an `internal var` so tests can point it at a mock server.
4. **No credentials:** do not fire hundreds of doomed requests. Skip network downloads, put one clear line in the miss summary and a banner ("No Roblox credentials: downloads will fail with 401. Add an API key in Settings."), and still load everything that is local or cached. A 401 with no credentials must not create a long-lived negative-cache entry.
5. **Decal hop:** when downloaded bytes are a small XML/rbxm wrapper with an image id, fetch that id and store the result under the **original** id (one hop only).
6. Tests with a mock HTTP server: correct host and headers per auth mode, the two-step flow, the Decal hop, and the no-credentials path making zero network calls.

Done when: with a valid API key, assets download, and with none the UI says why.

### Task 1: Diagnostics (small)

1. **Crash logger.** Install `Thread.setDefaultUncaughtExceptionHandler` at app start. On a crash, write `filesDir/crash_logs/crash-<timestamp>.txt` containing: stack trace, thread name, device model, Android version, `ActivityManager.memoryClass`, `isLowRamDevice`, current graphics tier, current place name, and the last 100 lines of the diagnostic ring buffer. Keep only the last 5 files. Then call the previous handler.
2. **`DiagLog`.** A tiny ring buffer (about 200 lines) with `info/warn/error`, also forwarded to `android.util.Log`. Use it everywhere errors are currently swallowed.
3. **Library screen:** a "Last crash" card with Copy, Share and Delete. Also add a "Share diagnostics" action that includes the asset miss summary and the unimplemented-API report.

Done when: a forced crash in a debug build produces a readable file shown in the app.

### Task 2: Correctness bugs

1. **OOM is not a permanent failure.** In `RbxAssetManager.decodeAndStore`, stop catching `Throwable` blindly. Return a result such as `OK`, `UNSUPPORTED`, `CORRUPT` or `OOM`. On `OOM`: shed caches (clear prepared textures, trim bitmap LRU), record a **transient** failure, do **not** write the negative cache. Only `CORRUPT`/`UNSUPPORTED` become permanent. Log the real reason (for mesh data, the `version` header line).
2. **Sim loop** (`EngineController.startSimulationLoop`, the `catch (_: Throwable)`): log through `DiagLog`, rate-limited per exception signature (class plus top stack frame), keep a counter in the HUD diagnostics, and let `OutOfMemoryError` trigger the cache shedding from step 1 instead of being ignored.
3. **Render-thread safety.** The GL thread must not iterate live, script-mutable collections.
   - Replace the per-part `part.children.any { it.className == "Bone" }` in `RenderBatchingAndLighting` with a cached flag set on load and on child add/remove.
   - `RbxRendererTargets` calls `vf.getDescendants()` for ViewportFrames on the GL thread: build that part list on the sim thread and pass it in the snapshot as an immutable list.
   - Wrap the body of `onDrawFrame` so an unexpected exception is logged through `DiagLog` (rate-limited) and the frame is skipped, instead of killing the app.
4. **Meshes that fall back to boxes must be visible in diagnostics.** In `resolvePartGeometryFull`, when a MeshPart has a mesh key but no decoded mesh, count it once per asset id (no per-frame logging) and include the reason from the asset failure map in the existing miss summary.

Done when: tests cover the OOM classification (inject a fake decoder that throws `OutOfMemoryError`) and confirm the negative cache is not written.

### Task 3: Roblox content import

**Goal:** resolve `rbxasset://` URIs from a user-supplied copy of the Roblox client `content` folder.

Evidence: map 1 has 64 unique `rbxasset://` paths and map 2 has 14. Examples: `fonts/families/SourceSansPro.json`, `fonts/arialbd.ttf`, `textures/particles/smoke_main.dds` (referenced hundreds of times), `textures/face.png`, `sky/sun.jpg`, `sky/moon.jpg`. Paths under `UXRAssets/` are custom content that will not exist in a stock client, so they must fail gracefully. `RbxAssetManager` currently only matches `rbxassetid://` and `?id=`, so all of these fail silently.

**Sources** (both optional, checked in this order):
1. **A ZIP of the content folder.** The user zips `content` on a PC. In the Library screen, add **"Import Roblox content"** that opens the file picker (`ACTION_OPEN_DOCUMENT`), checks free space with `StatFs`, then streams that **single file** into `filesDir/content.zip` on a background thread with a progress indicator and a Cancel button. Do not walk a folder tree through the Storage Access Framework (thousands of small files is far too slow). Show status afterwards ("Content: N files, X MB") and a Remove button.
2. **A plain folder** at `getExternalFilesDir(null)/content` (for `adb push content /sdcard/Android/data/com.aistudio.bloxforge.rbxlxr/files/`). Also check sibling `PlatformContent/pc` and `ExtraContent` if present.

**`RbxContentResolver`** (new, in `engine/`):
- API: `open(path): InputStream?` and `resolveFile(path): File?`. For ZIP entries that need a real path (fonts, audio), extract on demand to `cacheDir/content_extract/` and reuse, with a total size cap (about 64 MB) and oldest-first eviction.
- Open the ZIP with `java.util.zip.ZipFile` for random access. Build one lowercase-to-real-name map from the entry list on first use (this is fast). **Case-insensitive matching** is required because Roblox paths ignore case.
- Normalize `\`, strip query/fragment, URL-decode, **reject `..` and absolute paths**, and verify directory-source results stay inside the root.
- Cache hits and misses. Log each unresolved path once through `DiagLog`.
- At first use, log the top-level folder names found, since the layout varies by Roblox version.
- Expose a status string for the UI. No unbounded caches: decoded results go into the existing byte-bounded LRUs.

**Wire it in:**
- `RbxAssetManager`: recognize `rbxasset://` alongside `rbxassetid://`. These never go to the network. Decode through the existing paths so downsampling, caching and miss reporting stay consistent. A missing content file is "not imported", not a network failure.
- Particle textures (`.dds`): write a small `DdsDecoder` for DXT1/DXT3/DXT5 and uncompressed 32-bit RGBA/BGRA, top mip only, with size validation and a dimension cap. Unsupported variants log a warning and return null.
- Fonts: `fonts/families/*.json` lists faces for each weight and style. **Open a real file to confirm the schema before writing the parser.** Resolve to a `.ttf`/`.otf` and load it. Apply it where Roblox GUI text is drawn (see `ExperienceGuiOverlay.kt`) with a fallback to the current font.
- Default face (`textures/face.png`), sky sun/moon, and `Sound.SoundId` / `MeshId` values that use `rbxasset://`.

Done when: with no content imported, nothing changes. With a content zip imported, the `rbxasset://` paths from both maps resolve (check by logging the unresolved count), and tests cover case-insensitive lookup, `..` rejection and zip extraction.

### Task 4: Avatar meshes from content

**Problem:** `CharacterRigBuilder.makePart()` makes every limb a plain `Part` with `PartShape.Block` and no mesh, so all R6/R15 avatars and cloned rigs look like boxes.

1. After content import, **list the `avatar` folder** (and anything with `.mesh` files or character `.rbxm`/`.rbxmx` models) and write what you find to `DiagLog`. Do not guess the file names.
2. Map each rig part to the matching mesh file by name (for example `Head`, `Torso`, `Left Arm`, `UpperTorso`, `LeftHand`, and so on). Set it with the **same mechanism the file already uses** for `CharacterMesh` (`p.meshId = ...`), so the existing mesh pipeline renders it. The renderer scales a mesh to its part's `size` using the mesh bounds, so check that stretching looks right.
3. If the content folder has ready-made character models, prefer loading those through the existing rbxm parsing instead of hand-mapping parts.
4. Keep blocks as the fallback when a mesh is missing. The default face `Decal` should use `rbxasset://textures/face.png` when available.

Done when: a test with a small fake content folder shows rig parts getting mesh ids, and the same test without content still builds block rigs.

### Task 5: Low-end profile

1. **`MemoryProfile`** (new): from `ActivityManager.memoryClass`, `isLowRamDevice` and total RAM, choose the default `GraphicsQuality` on **first launch only** (the user's choice wins afterwards), asset download concurrency (2 on low, 4 mid, up to 8 high), and cache budgets (cap each cache at a small fraction of `memoryClass`). Currently `DEFAULT_CONCURRENCY = 8` and the HIGH budgets total about 320 MB.
2. **Quality tier gating** (extend what `GraphicsQuality` already controls):
   - LOW: post-processing off (the Bloom/DepthOfField FBO path in `RbxGLRenderer` ~286), shadows off, studs off, reduced render resolution through `SurfaceHolder.setFixedSize(width * scale, height * scale)`, and a frame limiter at about 30 FPS.
   - MEDIUM: post-processing off, shadow map 512 instead of 1024, mild resolution scale.
   - HIGH: current behavior.
3. **Textures:** turn `backgroundTextureCompression` off by default. Stop building the CPU mip chain and use `glGenerateMipmap` on upload. Decode opaque images as `RGB_565` on LOW. Do not keep both the bitmap and the prepared copy.
4. **Memory callbacks:** implement `ComponentCallbacks2.onTrimMemory`. At moderate levels, clear `preparedTextures` and trim the bitmap LRU. At critical levels, also trim the GL texture cache.
5. **Interpolate** avatar and camera between the last two published snapshots (a single alpha value from timestamps). Do not interpolate every part.
6. **Throttle audio occlusion raycasts** to a few per second per sound, and only for near, audible sounds.
7. **Check, and fix only if confirmed:** whether `terrainEngine.getChunkMeshes()` builds meshes on the GL thread. If it does, move the work to a background thread and limit uploads to a small number per frame.

Done when: on LOW tier the app starts with post-FX off and the render resolution reduced, and a unit test confirms `MemoryProfile` picks sensible values for sample device specs.

### Task 6: Bulk import of manually downloaded assets

Users can download assets on a PC (script: `download_assets.py`, which writes files named `<assetId>.<ext>`) and need to get hundreds of them into the app at once. The current `importLocalAsset(uri)` takes one file per tap.

1. In the Library screen add **"Import assets (zip)"**: pick one zip of files named `<assetId>.<ext>` and stream-extract it into `filesDir/local_assets/` on a background thread with progress and Cancel.
2. **Zip-slip protection:** ignore directories, flatten to the file name, and restrict names to `[0-9A-Za-z._-]`.
3. For each imported id: remove it from `decodedMeshes`, `decodedBitmaps`, `preparedTextures`, and clear its failure markers (as `importLocalAsset` already does).
4. In `resolveAssetById`, replace the 7 `File.exists()` probes per asset with a one-time directory listing index (`id` to file, matching by `<id>.` prefix, any extension). The decoder already sniffs bytes, so the extension does not matter.
5. Show "Local assets: N files" in settings.

Done when: a test imports a small zip and a place referencing those ids resolves them with no network.

## Deliverables

For each task: the list of files changed, a short summary, the tests added, and the test result (or a plain statement that tests could not be run). At the end, list anything you could not verify and anything you decided not to do because it would hurt low-end performance.

## Out of scope (do not do these)

Full deep-copy render snapshots, a new interpreter or JIT, Vulkan, clustered lighting, bigger shadow maps, BC7/ASTC encoders, or any change that raises memory use without a measured benefit.
