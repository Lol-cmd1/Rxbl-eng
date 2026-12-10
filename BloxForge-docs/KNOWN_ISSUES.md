# BloxForge — Honest Known Issues & Limitations

This document records the real, verified issues, gaps, and technical debt currently present in BloxForge after completing Phases 0–7 and APK packaging. Everything below is based directly on the current codebase, bundled real-map tests (`Hm...rbxl` and `some game.rbxl`), and Gradle/JVM verification runs.

---

## 1. Unverified on Real Android Hardware / Emulator

- **No on-device runtime testing in this build environment:** Because the build container has no Android emulator or ADB access, none of the Android-only subsystems have been executed on a real device yet:
  - OpenGL ES 3.0 rendering (`RbxGLRenderer`, `RbxShaderProgram`, shadow FBOs, instanced batches, glass/water refraction, `ViewportFrame` offscreen FBOs)
  - Touch controls, Compose HUD, and Studio drawers (`EnginePlayerScreen`, `ExperienceGuiOverlay`, `StudioDrawers`)
  - Live audio output (`RbxAudioEngine` `MediaPlayer` / `AudioTrack`, `AudioDspMixer`)
  - Live HTTPS fetches against Roblox asset CDN and Android Keystore `AES/GCM/NoPadding` encryption (`CredentialCipher`)
- **Offline Robolectric & Instrumented test gaps:**
  - `ExampleRobolectricTest`, `Phase3AssetsRobolectricTest`, and `Phase5ArchitectureTest` fail in this offline container (`AssertionError` in Robolectric `MavenArtifactFetcher` trying to fetch Android SDK jars from Maven). Only the 13 non-Robolectric JVM test classes currently execute cleanly offline.
  - `androidTest/` (`ExampleInstrumentedTest`) has not been run.

---

## 2. Gameplay & Roblox API Gaps (Observed on Bundled Maps)

### 2.1 Unimplemented APIs Still Hit on Real Maps
Running 10 simulation frames in `FinalChecklistJvmVerificationTest` against the two real `.rbxl` places produces zero fatal script crashes, but scripts still hit missing APIs:

- **`Hm...rbxl`** (`187,245` instances, `1,065` runnable scripts — **8 unique unimplemented hits**):
  - `Double.Y` (`78x`) — script math/indexing expecting an object/vector where a `Double` was returned
  - `Lighting.TimeOfDay` (`36x`) — string `"HH:MM:SS"` property is missing (only numeric `ClockTime` is implemented)
  - `nil.connect` (`34x`) — downstream failures from scripts calling deprecated lowercase `:connect(...)` on `nil` signals
  - `Humanoid.FallingDown` (`8x`)
  - `Humanoid.GettingUp` (`8x`)
  - `Humanoid.PlatformStanding` (`8x`)
  - `Lighting.Changed` (`6x`)
  - `Part.TouchEnded` (`4x`)
- **`some game.rbxl`** (`6,974` instances, `4` runnable scripts — **5 unique unimplemented hits**):
  - `nil.connect` (`4x`)
  - `Humanoid.FallingDown` (`1x`)
  - `Humanoid.GettingUp` (`1x`)
  - `Humanoid.PlatformStanding` (`1x`)
  - `Player.Chatted` (`1x`)

### 2.2 Stubbed Services & Hardcoded Instance Properties
- **Hardcoded `Sound` playback timers (`LuauInstanceGet.kt:774-775`):** `Sound.TimeLength` and `Sound.TimePosition` both unconditionally return `0.0`.
- **Stub-only Roblox services (`LuauServiceProxies.kt:143, 226`):** Services in `KNOWN_ROBLOX_STUB_SERVICES` (`MessagingService`, `MemoryStoreService`, etc.) return `StubServiceProxy` no-ops that log warnings rather than implementing real behavior. Unlisted service names passed to `GetService(...)` return `place.root.findFirstChild(svc)` or `nil`.
- **No-op / permissive cloud service mocks (`LuauValueAndServiceGet.kt:415-450`):**
  - `TeleportService:Teleport` / `TeleportAsync` / `ReserveServer` only log to console or fabricate a dummy `"rblx_reserved_..."` string; they do not switch places or create servers.
  - `BadgeService:AwardBadge` and `UserHasBadgeAsync` always return `true`.
  - `Chat:FilterStringAsync` and `FilterStringForBroadcast` return the unfiltered string as-is.
  - `PolicyService:GetPolicyInfoForPlayerAsync` returns a static policy table.
- **Unverified / inert map classes:** `WorldModel` (`5x` in `Hm...rbxl`), `AnimationController` (`1x` in `some game.rbxl`), `MaterialService` / `MaterialVariant`, and legacy `CharacterMesh` / `ShirtGraphic` appearance fidelity are either inert containers or only partially represented.

---

## 3. Luau Runtime & Client/Server Architecture

- **Shared mutable DataModel tree (`LuauRuntime.kt`):** Server and client scripts still read and mutate the same single `RbxPlace` instance tree in memory. Isolation is limited to blocking `LocalScript` access to `ServerScriptService`/`ServerStorage` (`LuauServiceProxies.kt:214-223`), separate `_G`/`shared` tables, and routing `RemoteEvent`/`RemoteFunction` across contexts. Client-side changes to Workspace/ReplicatedStorage are immediately visible to server scripts instead of living in a separate replicated client clone.
- **Tree-walking AST interpreter (`LuauEvaluator.kt`):** Source scripts are parsed into AST nodes and interpreted via tree walking rather than compiled into closures or bytecode for `LuauBytecodeVm`. `LuauBytecodeVm` only executes precompiled binary bytecode blobs, whereas real maps contain source scripts (`1,065` concurrent script coroutines in `Hm...rbxl`), increasing CPU cost and GC allocation per step.

---

## 4. Memory Footprint & Frame-Time Spikes

- **High object count on `Hm...rbxl` (`187,245` instances):** Although `RbxInstance` lazily allocates domain containers (`_constraint`, `_meshTex`, `_effect`, `_gui`, `_humanoid`, `_audio`, `_scriptAnim`), parsing `Hm...rbxl` still allocates ~187k full `RbxInstance` objects (including ~39,571 `Pose`, ~39,419 `IntValue`, ~6,115 `Keyframe`, ~33,128 `Part`, and ~19,655 `UnionOperation`), forcing `android:largeHeap="true"` in `AndroidManifest.xml:18`. Live Android device heap/RSS consumption has not been measured.
- **Frame-time hitches on `some game.rbxl`:** In 60-frame simulation + snapshot benchmarks (`RealMapsGoldenAndBenchmarkTest`), `some game.rbxl` averaged `5.33 ms` but spiked to `p95 = 55.26 ms` (well over a `16.6 ms` 60 FPS frame budget).

---

## 5. Rendering, Geometry, Physics & Audio Fidelity Approximations

- **Draco mesh decoding assumes uncompressed float attribute streams (`DracoAndCsgDecoder.kt:240-264, 391-425`):** After decoding sequential/Edgebreaker connectivity, the decoder expects raw `Float32` attribute streams (`buf.float`). Real production Roblox FileMesh v4+/v6+ Draco assets compressed with ANS/rABS entropy coding and integer quantization/prediction schemes are not decoded by this path and will fail or distort.
- **Heuristic CSG union probing (`RobloxMeshDecoder.kt:323-356`, `DracoAndCsgDecoder.kt:452-486`):** `CSGMDL` and `CSGK` mesh extraction scans fixed header offsets and known vertex strides (`24, 32, 36, 40, 84`) rather than parsing the full CSG binary schema.
- **2D overlay `SurfaceGui`s (`ExperienceGuiOverlay.kt:129-170`):** `SurfaceGui`s are projected to Compose boxes using `graphicsLayer` 3D rotation rather than rendered into offscreen textures inside the OpenGL depth pass. As a result, they cannot be properly depth-occluded by foreground 3D parts and have approximate perspective foreshortening.
- **`ViewportFrame` resolution cap (`RbxRendererTargets.kt:84`):** Offscreen `ViewportFrame` FBOs are fixed at `256x256` and read back to Compose `Bitmap`s.
- **Audio graph split (`RbxAudioEngine.kt`):**
  - When a `SoundId` fails to download or isn't cached offline, `playSoundNow()` plays a synthesized UI click chime fallback (`RbxAudioEngine.kt:159-163`).
  - `MediaPlayer`-backed `Sound` instances run outside the software `AudioDspMixer` PCM graph, so EQ/Reverb/Compressor/Distortion DSP effects in `AudioDspMixer` do not process `MediaPlayer` audio (only `PitchShiftSoundEffect` maps to `MediaPlayer.playbackParams.speed`).

---

## 6. Asset Delivery & Multiplayer Dependencies

- **Roblox CDN `HTTP 403` without user credentials:** Private or creator-scoped Roblox assets (many audio clips, animations, unions, and meshes) return `HTTP 403` unless the user manually configures a `.ROBLOSECURITY` cookie or Open Cloud API key in Settings or imports asset files into `local_assets/`.
- **Multiplayer has no included relay server and blocks `ws://`:**
  - `MultiplayerSessionManager` requires an external WebSocket relay URL (no server code ships in this repo; default mode is single-player).
  - `AndroidManifest.xml` does not declare `usesCleartextTraffic` or a `networkSecurityConfig`, so unencrypted `ws://` local LAN relay URLs are blocked by Android 9+ cleartext restrictions (`wss://` is required).

---

## 7. Code Hygiene, Build Config & Project Leftovers

- **Android `org.json` coupling breaks plain-JVM tests:** `RbxAssetManager.prefetchBatchLocations`, `AssetCacheAndCompression` (`NegativeAssetCache`), `MultiplayerSessionManager`, `LuauActorAndSync`, and `PlaceRepository` call `org.json.JSONObject`/`JSONArray` directly, throwing `Method ... not mocked` under plain JUnit unless bypassed (e.g., `enableBatchResolution = false` in `FinalChecklistJvmVerificationTest`) or run under Robolectric.
- **Large monolithic source files:** Many core files exceed the ~500-line modularity target, including:
  - `LuauRuntime.kt` (2,372 lines)
  - `LuauServiceProxies.kt` (1,725 lines)
  - `RbxInstance.kt` (1,643 lines)
  - `ExperienceGuiOverlay.kt` (1,538 lines)
  - `LuauAstAndParser.kt` (1,342 lines)
  - `RbxGLRenderer.kt` (1,286 lines)
  - `PhysicsWorld.kt` (1,239 lines)
  - `EngineController.kt` (1,224 lines)
- **Active Kotlin compiler warnings (`compileDebugKotlin`):** ~13 warnings remain across `MultiplayerSessionManager.kt` (`WebSocketListener` parameter name mismatches), `PhysicsConstraintSolver.kt` (unnecessary `!!`), `ExperienceGuiOverlay.kt` (constant `true` condition at line 398, unnecessary `!!`), and `TerrainVoxelEngine.kt` / `DracoAndCsgDecoder.kt` (deprecated `Zstd.decompressedSize`).
- **Build & template leftovers:**
  - `app/build.gradle.kts` keeps `isMinifyEnabled = false` in `release`, producing an unminified APK (~28 MB debug APK), and `signingConfigs.release` requires external `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` environment variables.
  - `AndroidManifest.xml:21,26` and `app/src/main/res/values/themes.xml:4` still reference `Theme.MyApplication`.
  - `.gitignore` does not exclude `apk/` (`apk/app-debug.apk` and `apk/app-debug.apk.idsig` are untracked binary artifacts in the repo root), and `BloxForge-docs/BLOXFORGE_PROJECT_OVERVIEW.md:30` still references the old filename `apk/BloxForge-debug.apk`.
