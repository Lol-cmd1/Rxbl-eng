# BloxForge

Native Android emulator for Roblox `.rbxl` (binary) and `.rbxlx` (XML) place files, built with Kotlin, Jetpack Compose, and OpenGL ES 3.0.

## Features

- **Place & Asset Parsers (`com.example.rbx.parser`)**: Binary `.rbxl` (ZSTD/LZ4/raw chunks) and `.rbxlx` XML loading, FileMesh decoding (v1–v6 + Draco/skinning), CSG union decoding, smooth voxel terrain decoding, and API-dump-driven schema defaults (`assets/roblox_api_dump.json`).
- **3D Renderer (`RbxGLRenderer`, `RenderBatchingAndLighting`)**: OpenGL ES 3.0 viewport with PCF sun shadows, procedural plastic studs, textured instancing, static spatial culling, dynamic lights, particle/beam/trail VFX, and ScreenGui / BillboardGui overlays.
- **Physics & Character Rigs (`PhysicsWorld`, `CharacterRigBuilder`)**: Fixed 60 Hz simulation on a dedicated thread with lock-free double-buffered render snapshots, multi-pass PGS/NGS constraint & stacking solver (`Motor6D`, `HingeConstraint`, `RopeConstraint`, `SpringConstraint`, `BallSocketConstraint`, `WeldConstraint`), exact wedge/sphere/cylinder collision, stair step-up, voxel water buoyancy, and R6/R15 avatar rigs.
- **Luau Runtime (`LuauRuntime`)**: AST evaluator and bytecode VM with separate Server/Client script contexts, in-process RemoteEvent/RemoteFunction routing, signals, coroutines, TweenService, DataStore, and unimplemented-API diagnostics.
- **Credential Hygiene**: Optional `.ROBLOSECURITY` cookies and Open Cloud API keys are encrypted at rest via Android Keystore (`AES/GCM/NoPadding`), redacted from logs/toString, and excluded from Android Auto Backup and device-to-device transfers.

## Running Unit Tests

```bash
./gradlew :app:testDebugUnitTest
```
