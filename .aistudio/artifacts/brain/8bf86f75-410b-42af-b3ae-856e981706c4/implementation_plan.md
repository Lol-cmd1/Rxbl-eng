# BloxForge 1:1 Fidelity Upgrade: Live StarterGui, Adaptive R6/R15 Rigs & Audio Engine

Closes the three largest remaining 1:1 gameplay and presentation gaps by cloning `StarterGui` live into `PlayerGui` with interactive `ScreenGui` and 3D-projected `BillboardGui` elements, switching seamlessly between articulated R6 and R15 avatars based on each place file, and adding full `Sound` / `SoundId` playback with responsive character SFX.

## User Review & Critical Decisions

> [!IMPORTANT]
> All four product decisions below were confirmed during discovery and lock the design direction for this milestone.

- **Confirmed Decision 1 — Top Priority Scope**: Focus on `StarterGui`, `ScreenGui`, and `BillboardGui` UI rendering paired with adaptive avatars and in-game audio.
- **Confirmed Decision 2 — Live GUI Cloning & Interaction**: Clone `StarterGui` descendants into `LocalPlayer.PlayerGui` on join so scripts modify live HUD elements at runtime and `TextButton` / `ImageButton` taps trigger `MouseButton1Click` / `Activated` Luau callbacks.
- **Confirmed Decision 3 — Adaptive R6 / R15 Avatar Rig**: Automatically detect `R6` vs `R15` from the `.rbxl` / `.rbxlx` DataModel (`StarterPlayer` / `Humanoid.RigType` / `StarterCharacter`) and support manual rig switching from the Escape Menu.
- **Confirmed Decision 4 — Hybrid SoundId & SFX Audio**: Resolve `SoundId` assets via local user overrides or public Roblox AssetDelivery with disk caching, paired with procedural character SFX (footsteps, jump, landing, death/reset) and a master volume control.

## 1. Overview & Core Concept

- **What It Does**:
  - **Live Experience UI (`StarterGui` → `PlayerGui`)**: Parses Roblox GUI hierarchies (`ScreenGui`, `BillboardGui`, `Frame`, `TextLabel`, `TextButton`, `ImageLabel`, `ImageButton`, `UICorner`, `UIStroke`, `UIListLayout`, `UIPadding`), clones them into `PlayerGui` on launch, projects `BillboardGui` anchors through the 3D camera into screen space, and renders crisp clickable Compose overlays synced with Luau scripts.
  - **Adaptive R6 / R15 Avatar & Appearance**: Detects whether a place targets classic **R6** (6-part blocky rig) or modern **R15** (15-part articulated rig with upper/lower limbs, hands, and feet), animates multi-joint walk/jump/fall poses, and applies `Shirt`, `Pants`, `BodyColors`, and `Accessory` meshes when present.
  - **In-Experience Audio & Character SFX**: Parses `Sound` and `SoundService` nodes, downloads/caches `SoundId` audio streams (`rbxassetid://...`) alongside local `.ogg`/`.mp3`/`.wav` overrides, attenuates 3D positional sounds attached to parts by distance, and plays crisp synthesized character footsteps, jump, and death SFX.
- **Target Audience / Persona**: Creators and Roblox enthusiasts running personal `.rbxl` / `.rbxlx` places on Android who expect real game HUDs, nametags, soundtracks, and era-accurate R6 or R15 movement without a PC client.
- **Key Value**: Places with menus, shops, stage indicators, overhead nametags, background music, and R15 obstacles become genuinely playable and interactive out of the box.

## 2. User Experience & Visual Design

- **Key User Flows**:
  1. **Joining a Place**: On launch, BloxForge reads the place's avatar rig setting (`R6` or `R15`), clones `StarterGui` into `LocalPlayer.PlayerGui`, starts background asset delivery for GUI `Image` textures, `Shirt`/`Pants` templates, and `SoundId` audio files, and starts Luau scripts.
  2. **Playing with Live ScreenGui & BillboardGui**: Experience-authored HUD frames, stage counters, and clickable shop/reset buttons appear directly inside the viewport layer (respecting `ZIndex`, `AnchorPoint`, `UDim2` scale+offset, and `IgnoreGuiInset`) beneath the Modern Roblox Topbar v2, while `BillboardGui` nametags and labels float cleanly above 3D parts and the player's head.
  3. **Hearing Ambient Music & Avatar SFX**: Background music (`Sound` with `Playing = true`, `Looped = true`) starts smoothly, 3D emitter sounds fade with distance from the camera, footsteps vary subtly with speed, jumping/landing plays tactile feedback, and the Escape Menu provides a master Volume slider and instant R6/R15 rig switcher.
- **Visual Identity & Theme**:
  - *Aesthetic Direction*: Faithful Modern Roblox Experience presentation — dark obsidian CoreGui chrome (`#0E131D`, `#111622`, `ElectricCobalt` `#2D7FF9`, `EmeraldPlay` `#10B981`) cleanly separated from user-authored `ScreenGui` colors, fonts, corners, and strokes.
  - *Typography & Hierarchy*: CoreGui and Studio drawers maintain bundled `Space Grotesk`, `Plus Jakarta Sans`, and `JetBrains Mono`; inside `ScreenGui` / `BillboardGui`, text respects Roblox `TextColor3`, `TextSize`, `TextScaled`, and `TextWrapped` with clean readability padding.
  - *Component Styling & Layout*: Edge-to-edge viewport with `WindowInsets` respected for CoreGui controls (`Topbar` / thumbstick / jump), while `ScreenGui` honors `IgnoreGuiInset` when `true` or offsets below the top bar when `false`. Every interactive `TextButton` / `ImageButton` provides ripple feedback and maps directly to Luau click signals.
- **Interactive Feedback & Motion**:
  - Tapping a `ScreenGui` `TextButton` or `ImageButton` animates subtle press feedback and fires `MouseButton1Click` / `Activated` in Luau, immediately updating live text, visibility, or `leaderstats`.
  - Switching between **R6** and **R15** in the Escape Menu rebuilds the character rig immediately without restarting the place.
  - Opening the Escape Menu pauses/attenuates spatial sound cleanly and exposes Volume & Rig controls alongside Graphics Quality, ClockTime, and People.

## 3. Key Product Decisions & Trade-Offs

- **Decision 1: Compose Overlay Renderer vs. Raw OpenGL UI Quads for `PlayerGui`**
  - *Chosen Approach*: Render cloned `PlayerGui` `ScreenGui` and projected `BillboardGui` trees as a dedicated Jetpack Compose overlay layer driven by throttled `EngineController` snapshots and `UDim2` layout math.
  - *Why*: Jetpack Compose natively handles anti-aliased rounded corners (`UICorner`), crisp borders (`UIStroke`), auto-scaling typography (`TextScaled`), `UIListLayout` stacking, hit-testing, and accessibility semantics without building a custom OpenGL SDF font rasterizer.
  - *Alternatives Considered*: Rendering textured UI quads in OpenGL ES; rejected because text shaping, clipping (`ClipsDescendants`), and clickable button dispatch would be fragile and blurry across screen densities.
- **Decision 2: Procedural Articulated Rig + Appearance Layering for R6 vs R15**
  - *Chosen Approach*: Determine the default rig (`R6` or `R15`) automatically from `StarterPlayer` / `Humanoid.RigType` / `StarterCharacter` inside the `.rbxl`, generate 6-part or 15-part kinematic transforms per frame, and allow runtime override from the Escape Menu.
  - *Why*: Most personal `.rbxl` files either target classic R6 obbies/crossroads or modern R15 experiences without bundling full character models; auto-detection with a manual toggle guarantees 1:1 proportions and animations in both cases.
  - *Alternatives Considered*: Locking to R6 only or requiring external rig asset downloads; rejected because R15 places look unnatural on R6 and offline/local places should never fail to spawn an avatar.
- **Decision 3: Hybrid Android `MediaPlayer` + Synthesized PCM SFX Bank**
  - *Chosen Approach*: Route `Sound` instances (`SoundId`) through `MediaPlayer` backed by cached local/downloaded audio files (`.ogg`/`.mp3`/`.wav`), while synthesizing crisp local PCM footsteps, jump, and reset SFX via `AudioTrack` / `SoundPool` when no custom character `SoundId` is supplied.
  - *Why*: Real `.rbxl` music and effects play natively via hardware codecs without external audio libraries, while character movement always feels responsive even offline or in minimal XML places.
  - *Alternatives Considered*: Bundling FFmpeg or silent stubs; rejected due to APK size bloat or broken immersion.

## 4. Technical Architecture & Data Strategy *(Technical Reference)*

- **Architecture & Component Diagram**:
```
┌──────────────────────────────────────────────────────────────────────────┐
│                        RBXL / RBXLX Place File                           │
│  StarterGui │ StarterPlayer (RigType) │ Sound / SoundService │ Parts     │
└──────┬──────────────────┬───────────────────────────┬────────────┬───────┘
       │                  │                           │            │
       ▼                  ▼                           ▼            ▼
┌──────────────┐   ┌──────────────┐           ┌──────────────┐  ┌──────────┐
│ PlayerGui    │   │ PhysicsWorld │           │RbxAssetMgr + │  │RbxGL     │
│ Cloner &     │   │ R6 / R15 Rig │           │RbxAudioEngine│  │Renderer  │
│ UDim2 Solver │   │ Kinematics   │           │(MediaPlayer +│  │Limbs,    │
│              │   │              │           │ PCM SFX)     │  │Clothing  │
└──────┬───────┘   └──────┬───────┘           └───────┬──────┘  └────▲─────┘
       │                  │                           │              │
       ▼                  ▼                           ▼              │
┌────────────────────────────────────────────────────────────────────┴─────┐
│                         EngineController & LuauRuntime                   │
│ • MouseButton1Click / Activated signals   • Sound:Play() / Stop()        │
│ • Projected BillboardGui screen rects     • Live PlayerGui & Tween sync  │
└───────────────────────────────┬──────────────────────────────────────────┘
                                │
                                ▼
┌──────────────────────────────────────────────────────────────────────────┐
│                      EnginePlayerScreen (Compose)                        │
│  [GLSurfaceView] ──► [Live PlayerGui & Billboard Layer] ──► [CoreGui v2] │
└──────────────────────────────────────────────────────────────────────────┘
```

- **Data Model & State**:
  - **GUI Properties**: Extend `RbxInstance` and binary/XML parsers (`0x07` `UDim2`, `0x0D` `Vec2`, `0x13` `Ref` resolution) for `UDim2` (`Position`, `Size`), `Vec2` (`AnchorPoint`), `Color3` (`BackgroundColor3`, `TextColor3`, `ImageColor3`), `Transparency`, `Visible`, `ZIndex`, `IgnoreGuiInset`, `TextScaled`, `TextSize`, `Image`, `StudsOffset`, `MaxDistance`, and `Adornee`.
  - **Avatar Rig State**: Add `AvatarRigType` (`R6`, `R15`) resolved from `RbxPlace` metadata/instances with live runtime override, plus `CharacterAppearance` (`Shirt`, `Pants`, `BodyColors`, `Accessory` mesh/handle offsets) consumed by `PhysicsWorld` and `RbxGLRenderer`.
  - **Audio State**: Parse `Sound` (`SoundId`, `Volume`, `Looped`, `Playing`, `PlaybackSpeed`, `RollOffMaxDistance`) and `SoundService`; track active `MediaPlayer` handles, master volume, and mute toggle inside `EngineController` and `EngineHudState`.
- **Interactive Component & State Mapping**:
  - **StarterGui → PlayerGui**: On place start, deep-clone `StarterGui` into `LocalPlayer.PlayerGui`, run any `LocalScript`s inside it, and publish a lightweight immutable GUI tree snapshot + projected `BillboardGui` screen anchors (`x, y, scale, visible`) every render tick when dirty or moving.
  - **GUI Button Clicks**: Tapping a `TextButton` or `ImageButton` invokes `controller.fireGuiButtonClick(instance.id)`, which dispatches `MouseButton1Click` / `Activated` listeners inside `LuauRuntime`, updates `Text` / `Visible` / `BackgroundColor3` / `leaderstats`, and bumps the UI revision counter.
  - **Sound Playback**: Setting `Sound.Playing = true` or calling `Sound:Play()` / `Sound:Stop()` in Luau triggers `RbxAudioEngine` to resolve the cached/local/fetched audio file via `RbxAssetManager`, apply 3D rolloff relative to the camera, and control playback cleanly across pause/exit lifecycle events.
- **Key Sequences & Integrations**:
  - Update binary `PROP` decoding for `UDim2` (`0x07`), `Vector2` (`0x0D`), and `Ref` (`0x13`) post-pass pointer resolution so binary `.rbxl` UI and `Adornee` links work without XML conversion.
  - Update bundled showcase places (`neon_ascent_obby.rbxlx` and `classic_crossroads.rbxlx`) with sample `StarterGui` HUDs, clickable buttons, `BillboardGui` stage/spawn markers, `R6`/`R15` rig metadata, and ambient/interactive `Sound` nodes so every new capability is immediately testable in the preview.
