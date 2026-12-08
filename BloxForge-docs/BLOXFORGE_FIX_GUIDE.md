# BloxForge: Fix Guide (for an AI coding agent)

## Context

- Android app (Kotlin, Jetpack Compose UI, OpenGL ES 3.0). It loads Roblox `.rbxl` / `.rbxlx` place files and **re-implements the engine around them**: DataModel, physics, Luau interpreter, renderer, audio. Private, personal use only.
- An `.rbxl` is only data, so rebuilding the engine is the correct approach. The goal is **fidelity**, not a different architecture.
- Package: `com.example.rbx`. Main folders:
  - `parser/` : rbxl/rbxlx parsing, mesh decoding, CSG/Draco
  - `model/` : `RbxInstance`, `RbxTypes` (`Vec3`, `CFrame`, `Color3`)
  - `engine/` : `EngineController`, `PhysicsWorld`, `LuauRuntime`, `RbxGLRenderer`, `RbxAssetManager`, `AnimationEngine`, etc.
  - `ui/` : Compose screens
  - Test maps: `app/src/main/assets/places/` (two real `.rbxl` files plus three small `.rbxlx`)
  - Tests: `app/src/test/java/com/example/RbxParserAndEngineTest.kt`
- **Read `MAP_SCAN_FINDINGS.md` first.** It holds data from scanning the two real maps (`rbx_scan.py`) and overrides the priorities below where they differ: legacy joints and body movers are quick, high-impact fixes; memory use of `RbxInstance` is the biggest risk for the 187k-instance map; the bytecode VM is low priority for these maps.
- These findings come from a **static read of the code, not from running it**. Line numbers and names are approximate. Verify each claim in the code (and profile where noted) before changing anything.

## Ground rules

1. Do **Phase 0 first**. It turns "everything feels off" into a ranked list from the real maps.
2. Make small, reviewable changes. Keep the build and tests green after each one (`./gradlew testDebugUnitTest`, if the environment allows).
3. Don't rewrite whole files. Extract and migrate gradually, and keep old paths working until the new ones are proven.
4. Add at least one test per fix. Use the real maps in `assets/places/` wherever possible.
5. Keep hot-path fields (`cframe`, `size`, `color`, `anchored`, and so on) as direct fields. Only the long tail of rare properties should move to generic tables.
6. Never log secrets (cookie, API key).

---

## Phase 0: Instrumentation (do first)

### 0.1 Unimplemented-API logger
- **Problem:** `LuauRuntime` has dozens of `else -> null` branches in property and method dispatch. Missing APIs silently return nil, and scripts fail later with "attempt to index nil".
- **Where:** `LuauRuntime.kt` (property/method `when` blocks, the `GetService` handler near line ~5108).
- **Fix idea:** Replace silent fallbacks with a helper like `unimplemented(className, member, scriptName, line)` that logs one WARN per unique `Class.Member` and then returns nil. Keep a counter map so the console can show "most-hit missing APIs".
- **Done when:** Running both real maps prints a ranked list of missing APIs.

### 0.2 Script errors with line numbers
- **Problem:** Runtime errors only log `e.message` plus the script name.
- **Fix idea:** Store a line number on each AST node (or statement) in the `Parser`. On error, wrap it with `script:line: message` and keep a lightweight call stack (function name and line).
- **Done when:** An error in a nested function shows a stack trace with lines.

### 0.3 Asset-miss report
- **Problem:** Failed fetches go into `failedKeys` silently. Missing meshes and textures look like "bad visuals".
- **Where:** `RbxAssetManager.resolveAssetById`, `preparePlaceAssets`.
- **Fix idea:** Record the failure reason per asset id (HTTP status, timeout, decode failure, no cookie). After loading, log a summary such as "142 requested, 97 ok, 31 HTTP 403, 14 decode failed" and expose it in the UI.
- **Done when:** Each map shows how many assets are missing and why.

### 0.4 Frame-time HUD
- **Fix idea:** Extend the existing `RenderTelemetry` and `EngineHudState` with ms per phase (snapshot, physics, Luau, audio, GL) and hitch detection (frame over 33 ms). Show it in the console or HUD.
- **Done when:** You can see which phase causes hitches.

---

## Phase 1: Character

### 1.1 Replace the stub character with a real rig
- **Problem:** Two unrelated characters exist. The visible one is a physics avatar whose limbs come from pose math (`PhysicsWorld.buildAvatarLimbs`, `buildR6Limbs`, `buildR15Limbs`). Scripts see a stub Model built in `LuauRuntime.initLocalCharacterModel()` that has only `HumanoidRootPart`, `Torso`, `Head` and a Humanoid stub, using R6 names even on R15. So `character["Left Arm"]`, `UpperTorso`, `LeftHand`, accessories and Motor6Ds are all nil.
- **Fix idea:**
  1. Build real rig templates (R6 and R15) as `RbxInstance` trees: correct part names, sizes, Attachments and `Motor6D` joints with proper C0/C1. If the place has `StarterPlayer.StarterCharacter`, clone that instead.
  2. Physics drives only the `HumanoidRootPart` (the capsule or sphere stays internal). Every frame, the rest of the rig is posed through Motor6D transforms.
  3. `AnimationEngine` already writes Motor6D transforms for workspace models, so reuse it for the player.
  4. The renderer draws the rig like any other parts or meshes. Then delete the separate limb generators.
  5. NPCs (Humanoid models in the workspace) should use the same code path.
- **Done when:** `character:FindFirstChild("Left Arm")` (R6) or `"LeftHand"` (R15) returns a real part, and animations visibly move the Motor6Ds.

### 1.2 Real Humanoid behavior
- **Problem:** `Humanoid.MoveDirection` is hardcoded to `Vec3.ZERO` (in the `HumanoidProxy` property switch).
- **Fix idea:** Expose real values from `PhysicsWorld` (input direction in world space, `HipHeight`, `WalkSpeed`, `JumpPower`/`JumpHeight`, `AutoRotate`, state machine and `StateChanged`, `Running`, `Jumping`, `FreeFalling`, `Seated`, `Died`). Prefer making the real Humanoid instance the source of truth, so these are normal properties on it instead of proxy special cases.
- **Done when:** A script that reads `MoveDirection` or listens to `Humanoid.Running` behaves like Roblox.

### 1.3 Appearance
- **Fix idea:** Body colors, shirts, pants, face and accessories (Handle + Attachment matching) as real instances parented to the character. Layered clothing and IK (`WrapLayer`, `IKControl`) come after the basics.

---

## Phase 2: Scripts

### 2.1 Unknown services
- **Problem:** `GetService` falls back to `place.root.findFirstChild(name)`, which returns nil for unimplemented services (for example `MessagingService`).
- **Fix idea:** Warn through the 0.1 logger. Return a lightweight stub service object (methods are no-ops that return nil, with a warning) for known-but-unsupported services so scripts keep running. Only return nil for names that are not real Roblox services.

### 2.2 Server/client split
- **Problem:** `Script` and `LocalScript` run in one shared context. RemoteEvents loop back through `MultiplayerSessionManager`. Games that depend on replication break.
- **Fix idea (rough, staged):**
  1. Introduce a `ScriptContext { Server, Client }` chosen per script from class and `RunContext` (Script = server, LocalScript = client, `RunContext` overrides).
  2. Give each context its own globals and its own view of services. `RunService:IsServer()` / `IsClient()` answer by the calling script's context. `Players.LocalPlayer` is nil on the server. `ServerStorage` and `ServerScriptService` are not visible to client scripts.
  3. Route `RemoteEvent` / `RemoteFunction` between contexts **in-process** through a queue (with a one-frame delay and argument copying), instead of through the multiplayer manager.
  4. Run `ReplicatedFirst` scripts before the rest on the client.
  5. Later, if needed, give the client its own replicated copy of the instance tree.
- **Done when:** A typical server-script plus LocalScript plus RemoteEvent game works with the right errors for illegal access.

### 2.3 Interpreter performance
- **Problem:** Tree-walking evaluator over data-class AST nodes with string operators (`Binary(op: String, …)`), and identifiers resolved by name at runtime.
- **Fix idea:** At parse time, resolve locals and upvalues to slot indices and convert operators to enums. Then optionally compile AST nodes to closures. Benchmark with a loop-heavy script before and after.

### 2.4 Bytecode VM coverage (low priority for the two bundled maps: every script has source)
- **Problem:** `LuauBytecodeVm` exists but its opcode coverage is unverified. Scripts saved as bytecode only (no source) depend on it.
- **Fix idea:** Write a test that extracts every bytecode script from the real maps and runs a decode and dry-run pass. List unsupported opcodes and implement them.

### 2.5 Gaps found by scanning the real maps
- See `MAP_SCAN_FINDINGS.md` for evidence and fix ideas. Short list: legacy joints (`ManualWeld`, `Glue`, `Snap`, `Rotate`), `BodyGyro`/`BodyPosition`/`BodyAngularVelocity`, `Humanoid.MoveToFinished`, `Motor6D:SetDesiredAngle`, `InsertService:LoadAsset`, avatar descriptions (`HumanoidDescription` and friends).
- Re-run `rbx_scan.py` after each fix and track the gap counts.

### 2.6 Structure
- **Fix idea:** Split the 7.5k-line `LuauRuntime.kt` into files by responsibility (lexer/parser, evaluator, service proxies, instance API, signals). Do this after 2.1 to 2.4 so the diffs stay readable.

---

## Phase 3: Assets

### 3.1 Parallel loading with priority
- **Problem:** `preparePlaceAssets` fetches one asset at a time in a `for` loop.
- **Fix idea:** Use a bounded pool (for example 6 to 8 concurrent requests). Sort by priority: assets near the spawn or camera first, then sky and UI, then the rest. Consider the batch endpoint of Roblox's asset delivery API, and confirm the current endpoint (the code uses the v1 `assetdelivery` URL).

### 3.2 Retry and failure handling
- **Problem:** Any failure, including a timeout, goes into `failedKeys` for the whole session.
- **Fix idea:** Distinguish permanent failures (403/404, decode failure) from transient ones (timeouts, 5xx, 429). Retry transient ones with exponential backoff. Keep permanent ones in a persistent negative cache with an expiry.

### 3.3 Texture quality and memory
- **Problem:** `decodeAndStore` downsamples to a hard 512 px, and bitmaps live in unbounded maps.
- **Fix idea:** Make the cap depend on the graphics quality tier. Add an LRU for decoded bitmaps and GPU textures. Consider ETC2/ASTC compression for large textures, and upload mipmaps on a background thread where possible.

---

## Phase 4: Rendering

### 4.1 Instancing for textured parts
- **Problem:** `drawOpaquePartsBatched` only instances untextured groups of 4 or more. Textured, skeletal and union parts each get their own draw call through `drawPartOrUnion`, and real maps are mostly textured MeshParts.
- **Fix idea:** Group by (mesh, texture/material set) and instance those groups too. Use texture arrays or bindless-style batching where the GLES version allows.

### 4.2 Static batching and spatial culling
- **Problem:** `EngineController.captureRenderSnapshot()` loops over **every part every frame**, doing CPU sphere culling.
- **Fix idea:** Build a BVH or uniform grid over anchored parts and rebuild it only when `place.staticPhysicsRevision` changes. Merge static anchored parts into chunked vertex buffers. Only dynamic parts stay per-frame. Reuse the same structure for physics queries and raycasts.

### 4.3 Cache what the snapshot rescans
- **Problem:** Each frame the snapshot scans every part's children for lights, calls `luauRuntime.playerGui.getDescendants()` for ViewportFrames, walks highlight descendants, and copies `place.lighting`.
- **Fix idea:** Keep caches for lights, ViewportFrames and highlights, and update them from child added/removed events (or a dirty flag). Copy lighting only when it changed.

### 4.4 Allocation reduction
- **Problem:** `Vec3` and `CFrame` are immutable data classes, so hot loops allocate. The transparent sort computes `(a.position - camPos).lengthSq()` inside the comparator.
- **Fix idea:** Precompute sort keys once per part as floats and sort by key. Use scratch `FloatArray`s in the culling, physics broadphase and constraint loops. Verify with the Android allocation profiler before and after.

### 4.5 Lighting
- **Problem:** Dynamic lights are capped at 8 and chosen globally.
- **Fix idea:** Per-object or per-tile light selection (clustered or tiled), with the nearest and brightest lights first.

---

## Phase 5: Architecture

### 5.1 Threading
- **Problem:** `stepFrame` (physics, Luau, audio) and `captureRenderSnapshot` share one global `lock`, so they block each other.
- **Fix idea:** Run the simulation on its own fixed-tick thread (60 Hz, keep the accumulator in `PhysicsWorld`). Publish an **immutable snapshot** through an `AtomicReference` that the GL thread reads without locking (double buffer). Send input to the sim thread through a queue. Throttle UI `StateFlow` updates.

### 5.2 Data model from the Roblox API dump
- **Problem:** `RbxInstance` has about 369 hand-written fields plus a parallel `properties` map. Every Part carries constraint, IK, seat and light fields it never uses.
- **Fix idea (staged):**
  1. Ship Roblox's API dump (class hierarchy, properties, types, defaults, enums) as an asset and load it into `ClassDescriptor` / `PropertyDescriptor` tables.
  2. Move rare, class-specific fields (constraints, IK, seat, light, GUI) into per-class data objects or the generic property bag, with defaults from the descriptors.
  3. Keep hot fields as direct fields.
  4. Route `GetPropertyChangedSignal`, attributes and replication through the same property setter.
- **Done when:** A new class or property only needs descriptor data, not new fields.

### 5.3 Lookups
- **Problem:** Linear searches such as `place.allParts.firstOrNull { it.id == partId }` in the multiplayer part-transform callback.
- **Fix idea:** Add an id-to-instance map maintained on add/remove.

### 5.4 File sizes
- **Fix idea:** Split `PhysicsWorld`, `RbxInstance`, `RbxGLRenderer` and `EngineController` by responsibility once the behavior-changing work above is stable.

---

## Phase 6: Physics

- A fixed 60 Hz step with an accumulator and a spatial hash already exist, and no specific bugs were found by reading.
- **Do not refactor blindly.** First write stress tests for stacking, constraints (hinge, rope, spring, motors), seats and vehicles, and moving platforms. Fix only what the tests show.
- After the character rework (Phase 1), re-test the avatar against slopes, stairs, moving platforms, water and ladders.

---

## Phase 7: Security and hygiene

- **Cookie and API key:** `PlaceRepository` stores `roblox_cookie` and the Open Cloud key as plain strings in Preferences DataStore. A `.ROBLOSECURITY` cookie gives access to the account. Store these with Android Keystore-backed encryption, exclude them from backup (check `backup_rules.xml` and `data_extraction_rules.xml`), and never log them.
- **Template leftovers:** Remove the Gemini key plumbing (`secrets` plugin, `.env.example`), the unused `google-services` plugin, and the boilerplate `README.md`. Check `metadata.json` too.
- **Tests:** Split the 3,287-line `RbxParserAndEngineTest.kt` by area. Add golden tests that load the two real `.rbxl` maps (instance counts, script counts, no parser warnings regressions) and a basic frame-time benchmark.
- **Release build:** `isMinifyEnabled = false` is fine for a personal build, but revisit it if the app size or startup time matters.

---

## Suggested order

1. Phase 0 (all of it)
2. Phase 1 (character)
3. Phase 2.1, 2.4, then the most-hit missing APIs from the 0.1 log
4. Phase 3 and Phase 4.1 to 4.4
5. Phase 5.1 (threading), then 5.3
6. Phase 2.2 (server/client split) and 5.2 (API dump data model)
7. Phase 6 and Phase 7 as the tests and cleanup allow

## Final checklist

- [ ] Missing-API log and asset-miss report exist and were checked on both real maps
- [ ] Errors show script, line and stack
- [ ] Player and NPCs use real rigs with Motor6Ds
- [ ] `Humanoid` properties and events are real
- [ ] Unknown services warn and stub instead of returning nil
- [ ] Server/client contexts with in-process remote routing
- [ ] Assets load in parallel, with retry and priority
- [ ] Textured parts are instanced, static parts are batched, culling uses a spatial structure
- [ ] Snapshot no longer rescans lights, GUIs and highlights each frame
- [ ] Sim and render run on separate threads with a lock-free snapshot
- [ ] Property tables come from the API dump
- [ ] Credentials are encrypted and excluded from backup
- [ ] Golden tests use the real maps
