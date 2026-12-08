# BloxForge: Project Overview (for an AI coding agent)

## What it is

BloxForge is a **private, personal-use Android app** that loads Roblox place files (`.rbxl` binary and `.rbxlx` XML) and plays them on-device. It is not a wrapper around the Roblox client. It is a **from-scratch re-implementation of the parts of the Roblox engine needed to run a place**:

- the DataModel (the instance tree)
- physics and the avatar controller
- a Luau script interpreter written in Kotlin
- an OpenGL ES 3.0 renderer
- audio, GUI, terrain, animation and optional multiplayer sync

The app's own metadata describes it as a "personal native RBXL/RBXLX Roblox place emulator with a custom OpenGL ES 3.0 3D engine, physics, R6 avatar, and Luau script runtime."

## What it is not

- It does not run Roblox's real engine or client code. An `.rbxl` file is only data (instances, properties, scripts), so everything that gives it behavior is re-implemented here and approximated.
- It is not a public product. It is built for the owner's own use with their own place files.
- Fidelity to real Roblox is the main quality measure. See `BLOXFORGE_FIX_GUIDE.md` for the known gaps.

## Origin and tech stack

- Generated from a Google AI Studio Android template (the `README.md`, `.env.example`, Gemini key plumbing and `google-services` plugin are template leftovers, not features).
- Kotlin, Jetpack Compose (Material 3) for UI, Navigation Compose, coroutines.
- OpenGL ES 3.0 for rendering (`GLES30`, `GLSurfaceView`-style renderer).
- OkHttp for asset downloads and the multiplayer WebSocket.
- `zstd-jni` and an in-repo LZ4 block decoder for rbxl chunk decompression.
- Preferences DataStore for settings.
- Tests: JUnit and Robolectric.
- Gradle project: module `app`, application id `com.aistudio.bloxforge.rbxlxr`, `minSdk 24`, `targetSdk 36`. A prebuilt debug APK is in `apk/BloxForge-debug.apk`.

## User-facing flow

1. **Library screen** (`ui/LibraryScreen.kt`, driven by `ui/BloxViewModel.kt`)
   - Lists bundled places and imported places, with filter (all/bundled/imported) and search.
   - Import a place from a file URI, import a local asset (mesh/texture/audio named by its Roblox asset id), clear the asset cache, delete an imported place, and edit settings (dark theme, camera sensitivity, optional Roblox cookie and Open Cloud API key).
2. **Launch** a place with an initial camera mode. `BloxViewModel.launchPlace` loads the place and creates an `EngineController`.
3. **Player screen** (`ui/EnginePlayerScreen.kt`)
   - Hosts the GL view and the touch controls (joystick, jump, camera drag/zoom, tool slots).
   - Draws Roblox GUI (`ui/ExperienceGuiOverlay.kt`) and core UI such as chat and leaderboard (`ui/ModernCoreGui.kt`) in Compose.
   - Studio-style drawers (`ui/StudioDrawers.kt`): Explorer/Properties, a developer console and environment settings.
   - Camera modes include play (third and first person, shift-lock) and a studio free-cam.

## Pipeline: file to running place

```
.rbxl / .rbxlx bytes
  -> parser/RbxPlaceLoader        (auto-detects binary vs XML)
     -> RbxlBinaryParser (chunks, LZ4/zstd) or RbxlxXmlParser
     -> RbxInstance tree (the DataModel)
  -> RbxPlace                     (the tree plus categorized lists: parts, scripts, sounds,
                                   constraints, spawn points, GUIs, lighting, terrain, asset URLs)
  -> engine/EngineController      (owns everything at runtime)
       PhysicsWorld, LuauRuntime, ParticleSystem, BeamTrailSystem,
       RbxAudioEngine, MultiplayerSessionManager, RbxAssetManager
  -> engine/RbxGLRenderer         (draws a RenderSnapshot each frame)
```

## Module map

### `parser/`
- `RbxPlaceLoader`: entry point. Finds Workspace, Lighting and the Starter* containers, collects typed lists, detects the avatar rig type, reads terrain (`SmoothGrid`, `MaterialColors`) and clouds.
- `RbxlBinaryParser`, `Lz4BlockDecoder`, `RbxlxXmlParser`: file format parsing.
- `RobloxMeshDecoder`: FileMesh versions and CSG union mesh data.
- `DracoAndCsgDecoder`: Draco and CSG/union decoding.

### `model/`
- `RbxInstance`: one node of the DataModel. A large hand-written class with hot fields (`cframe`, `size`, `color`, `anchored`, and so on) plus many class-specific fields and a `properties` map.
- `RbxTypes`: `Vec3`, `Color3`, `CFrame` (immutable data classes), enums for materials, shapes and surfaces.
- `BrickColors`: BrickColor palette.

### `engine/`
- `EngineController`: the hub. `stepFrame(dt)` advances physics, scripts, particles, beams, audio and multiplayer broadcast. `captureRenderSnapshot()` builds what the renderer draws (culling, lights, avatar limbs, GUI projections). It also exposes input handlers, HUD state (`StateFlow`) and chat. A single `lock` guards most of it.
- `PhysicsWorld`, `PhysicsPgsAndIk`: fixed 60 Hz step with accumulator, spatial hash for static parts, avatar controller (walk, jump, swim, seats, tools), dynamic rigid bodies with a PGS contact solver, constraints (weld, hinge, rope, spring, motors, align/velocity movers and more), IK. The visible avatar is built from procedural R6/R15 limbs.
- `LuauRuntime` (about 7.5k lines): tokenizer, parser and **tree-walking interpreter** for Luau, using coroutines for yielding (`task.wait`, `wait`, tweens). It exposes Roblox APIs as proxy objects: services (Workspace, Players, RunService, TweenService, UserInputService, CollectionService, DataStoreService, MarketplaceService, HttpService, TextChatService and others), Instance methods, signals, RemoteEvents/Functions, BindableEvents, tools, GUIs, animations and Humanoid.
  - Luau values are plain Kotlin objects (numbers as `Double`, `String`, `Boolean`, `Vec3`, `RbxInstance`, `NativeFn`, proxy objects).
  - Related files: `LuauStandardLibs` and `LuauExtraLibs` (string, table, math, os and others), `LuauTweenHelper` (tweens and raycasts), `LuauDataStoreManager` (file-backed local DataStore), `LuauActorAndSync` (Actors and parallel Luau), `LuauBytecodeVm` and `LuauBytecodeInspector` (running or inspecting compiled bytecode scripts).
- `RbxGLRenderer`, `RbxShaderProgram`, `MeshGenerator`: GLES3 forward renderer with instanced batches, shadow-map FBOs, a procedural sky cubemap, post-processing, terrain chunks, water, particles, beams and trails, highlights, ViewportFrames rendered offscreen, billboards and SurfaceGuis (projected to screen).
- `TerrainVoxelEngine`: voxel and smooth-grid terrain meshing.
- `AnimationEngine`: keyframe animation tracks blended onto Motor6Ds and avatar joints.
- `ParticleSystem`, `BeamTrailSystem`: ParticleEmitter, Beam, Trail.
- `RbxAudioEngine`, `AudioDspMixer`: Sound playback, spatial audio, simple DSP, and the newer AudioPlayer/Emitter/Listener/Wire objects.
- `RbxAssetManager`: asset resolution order is (1) local imports, (2) disk cache, (3) Roblox asset delivery over HTTPS (optionally with the user's cookie or API key). It decodes meshes and bitmaps (textures are downsampled to 512 px) and reports progress.
- `MultiplayerSessionManager`: optional peer sync over a **WebSocket relay** (room id and relay URL). It syncs avatar state, part transforms, RemoteEvent traffic and chat. A relay server is not part of this repository.
- `Math3D`: matrices, rays, helpers.

### `data/`
- `PlaceRepository`: bundled places (from `assets/places/`), imported places (stored under `filesDir/places` with a JSON index), and persisted settings.

## Bundled places

In `app/src/main/assets/places/`:

- `classic_crossroads.rbxlx`, `midnight_skyline.rbxlx`, `neon_ascent_obby.rbxlx`: small XML sample places.
- `Hm...rbxl` (about 3.4 MB) and `some game.rbxl` (about 2.7 MB): real binary places. These are the best test cases for parser, performance and script compatibility.

## Per-frame data flow

```
touch input -> EngineController (joystick, jump, camera, GUI events)
stepFrame(dt): PhysicsWorld.step -> LuauRuntime.step -> particles/beams -> audio -> multiplayer -> HUD projection
captureRenderSnapshot(): cull parts, collect lights, build avatar limbs, project GUIs -> RenderSnapshot
RbxGLRenderer.onDrawFrame(): consume snapshot -> shadow pass -> sky -> opaque -> terrain -> transparent -> particles/beams -> post FX
Compose overlays: HUD, GUIs, chat, drawers (read from EngineHudState)
```

Check the call sites in `EnginePlayerScreen` and `RbxGLRenderer` to see which thread runs `stepFrame` and which thread captures the snapshot.

## Conventions and gotchas

- Instance ids are strings. Some code finds instances by linear search over `place.allParts`.
- `Vec3` and `CFrame` are immutable, so math in hot loops allocates.
- Placeholder or auto-created instances use ids such as `STARTER_GUI_EMPTY` and `CHAR_HRP`.
- Scripts run in one shared context. There is no real server/client separation.
- Unimplemented Luau APIs often return nil silently.
- The scripts' view of the player character is a small stub model that is synced from the physics avatar.
- Many classes of behavior are approximations of Roblox. When changing behavior, compare against real Roblox semantics, not just what the code currently does.

## Build and test

- Open the project in Android Studio, or run `./gradlew assembleDebug` and `./gradlew testDebugUnitTest`.
- The template README mentions a `GEMINI_API_KEY` in `.env` and a `signingConfig` line to remove. The Gemini key is not used by the app itself.
- The main test file is `app/src/test/java/com/example/RbxParserAndEngineTest.kt`.

## Related file

`BLOXFORGE_FIX_GUIDE.md` lists the known problems and a phased plan to fix them.
