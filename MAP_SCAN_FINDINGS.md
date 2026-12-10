# Real-map scan findings (for the AI agent)

These findings come from scanning the two real maps in `app/src/main/assets/places/` with `rbx_scan.py`, then spot-checking the most important results against the engine source. Use this as the current prioritized compatibility guide. Raw output is in `scan_report.md`.

## How this was produced

```
python3 rbx_scan.py <path>/app/src/main/java/com/example/rbx <out_dir> "<map1>.rbxl" "<map2>.rbxl"
```

- The scanner is pure Python (own LZ4 decoder, no dependencies). It reads the binary chunks, class histogram, scripts, parent links and asset references.
- "Gap" means the name never appears as a string literal in the engine source. It is a **triage signal, not proof**.
- Items marked **Verified** were checked by grepping the source. Items marked **Check** still need a human or an on-device test.
- **Re-run the scanner after each fix.** The gap lists should shrink. That gives a cheap regression metric without needing an Android device.

## Scale of the two maps

| | `Hm...rbxl` (map 1) | `some game.rbxl` (map 2) |
|---|---|---|
| Instances | **187,244** | 6,973 |
| Parts / Unions / MeshParts | 33,128 / 19,655 / 235 | 2,559 / 303 / 285 |
| Scripts | **1,075** (46k lines) | 17 (2.5k lines) |
| Script types | 1,070 Script, 5 LocalScript | 13 LocalScript, 2 Script, 2 ModuleScript |
| Where scripts live | 1,053 under Workspace | 12 under ServerStorage |
| Scripts with empty source | 0 | 0 |
| Unique asset ids | **488** (224 are `UnionOperation.AssetId`) | 254 (46 MeshIds, 37 Decals) |
| Notable | ~45,700 `Pose` + `Keyframe` instances, ~39,400 `IntValue` | 169 Motor6D, 18 Humanoids |

What this changes in the plan:

- **Memory is the biggest risk for map 1.** `RbxInstance` has ~369 fields plus several per-instance collections (`ArrayList(0)`, `HashMap(0)`, `HashSet(0)`). My rough estimate is 1.5 to 2 KB per instance, so ~300 MB or more for 187k instances. The manifest has `largeHeap=true`, which does not remove this risk. This is an estimate, so measure it.
  - Quick win: do not create fat `RbxInstance` objects for `Pose`, `Keyframe`, `IntValue`, `StringValue`, `CFrameValue` and similar (about 90k instances, roughly half the tree). Use a slim node type or decode animation data natively.
  - This raises the priority of the Phase 5.2 data-model work.
- **Both maps have script source for every script.** The bytecode VM (Phase 2.4) is **low priority** for these maps.
- **Map 1 is almost all server scripts** (1,070 vs 5 LocalScripts). The server/client split (Phase 2.2) matters less for it, but map 2 has 13 LocalScripts.
- **Asset loading is large.** 488 unique ids with a sequential fetch loop means a very long wait. Parallel loading (Phase 3.1) is high priority.
- **1,070 scripts started at once** in a tree-walking interpreter means startup cost and per-frame cost both matter (Phase 2.3).

## Verified gaps, ranked by impact

### 1. Legacy joints are ignored (visual breakage). Verified
- **Evidence:** `Rotate` x229, `ManualWeld` x23, `Glue` x13 in map 1. `ManualWeld` x32 and `Snap` x2 in map 2. The loader's constraint list (`RbxPlaceLoader.kt`, ~line 109) and `PhysicsWorld.stepConstraints` (~line 1175) only handle `Weld`, `WeldConstraint` and `Motor6D` for attachment.
- **Effect:** Parts joined by these joints are not held together, so models and structures can fall apart or scatter.
- **Fix idea:** Treat `ManualWeld`, `Glue`, `Snap` and `Rotate` as `Weld`-like joints (`Part0`, `Part1`, `C0`, `C1`) in the loader's list, in the parser's property reads and in the constraint step. Add a test that loads each map and checks that these joints are registered.

### 2. Legacy body movers missing. Verified
- **Evidence:** `BodyGyro` x131, `BodyPosition` x6, `BodyAngularVelocity` x1 (map 1). `BodyVelocity` and `BodyForce` are handled; these are not.
- **Fix idea:** Add them to the loader's constraint list and implement them in the physics step next to the existing movers (target CFrame/position, `MaxTorque`/`MaxForce`, `P`, `D`).

### 3. `Humanoid.MoveToFinished` missing. Verified (no literal in source)
- **Evidence:** 15 script uses in map 1.
- **Effect:** NPC walking scripts that wait on this signal hang forever.
- **Fix idea:** Fire it when a `MoveTo` target is reached, or after the 8-second timeout Roblox uses. Make it work for workspace Humanoids as well as the local player. **Check** how `MoveTo` is implemented at the three places in `LuauRuntime.kt` (~lines 4161, 4286, 4415).

### 4. `SetDesiredAngle` missing. Verified (no literal in source)
- **Evidence:** 64 uses in map 1, 8 in map 2.
- **Likely cause:** Legacy R6 `Animate`-style scripts driving `Motor6D` joints. **Check** by opening one such script from the map.
- **Effect:** Those NPCs or characters will not animate.
- **Fix idea:** Implement `DesiredAngle`, `MaxVelocity` and `SetDesiredAngle` on `Motor6D`/Motor, moving the joint's rotation toward the target at the given speed each step.

### 5. `InsertService:LoadAsset` unsupported. Verified
- **Evidence:** 51 calls in map 1. `InsertService` is not in the `GetService` handler, so it falls through to `findFirstChild` and returns the raw instance, which has no methods.
- **Fix idea:** Add an `InsertService` proxy with `LoadAsset(id)` that fetches the asset through `RbxAssetManager`, parses it (the rbxm/rbxmx formats share the chunk structure that `RbxlBinaryParser` already reads), and returns a `Model` containing the result. When offline or on failure, return an empty `Model` and log a warning.

### 6. Avatar descriptions and character appearance. Verified
- **Evidence:** `BodyPartDescription` (96 / 102), `AccessoryDescription` (14 / 92), `HumanoidDescription` (16 / 17), `CharacterMesh` x15, `ShirtGraphic` x2. Methods: `ApplyDescription`, `GetHumanoidDescriptionFromUserId`, `CreateHumanoidModelFromDescription`, `AddAccessory`, `ScaleTo`, `GetScale`.
- **Fix idea:** Handle these as part of the character rework (Phase 1.3). Apply descriptions to a real rig: body parts, accessories, clothing and scale.

### 7. Smaller gaps. Verified
- `Instance.new("Explosion")` and `Instance.new("Smoke")` (4 each, map 1).
- `SetCore` x2, `ReserveServer`, `GetUserIdFromNameAsync`, `KeyframeSequenceProvider:RegisterKeyframeSequence`, `IsUserFeatureEnabled` (8 in map 1).
- `WorldModel` x5 (map 1), `AnimationController` x1 (map 2).
- Several service instances in the maps (`AssetService`, `MaterialService`, `GamePassService`, `PermissionsService` and others) have no mention in the engine. Most will be inert containers. **Check** `MaterialService` in particular, since it can hold `MaterialVariant` overrides that affect visuals.

## Probably not real gaps (scanner false positives)

- **`BindableEvent` / `BindableFunction` (21 and 8 in map 1):** no class literal exists, but `LuauRuntime.kt` handles `Fire` and `Invoke` generically (~lines 4883 and 4888) and has listener maps for them. **Check** that `Instance.new("BindableFunction")` works, since map 2 uses it once.
- **`Configuration`:** a plain container, so generic handling is probably enough.

## Recommended implementation priorities

1. Prioritize legacy joints and body movers (items 1 and 2 above); they are relatively small fixes with high visual impact.
2. Reduce memory overhead for `Pose`, `Keyframe`, and Value instances, and keep asset loading prioritized.
3. Keep bytecode VM coverage low priority for these two maps; every bundled script has source.
4. Add support for `MoveToFinished`, `SetDesiredAngle`, `InsertService`, and avatar descriptions.
5. Re-run `rbx_scan.py` after changes and track the gap counts as a regression signal.

## Limits of this analysis

- It is static. Nothing was run on a device, so real behavior, frame rate and memory use are unmeasured.
- The scanner reads only string-typed properties, and only LZ4 chunks. Both maps decoded cleanly, but other maps may contain zstd chunks it will report but not decode.
- Method and signal names are matched by regex on script text. Dynamic access (`obj[name]()`) and names built at runtime are not seen.
