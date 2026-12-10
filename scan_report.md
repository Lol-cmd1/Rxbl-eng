# Map compatibility scan

Engine literals indexed: 1,873. GetService names handled: 38.

> Triage signal only. 'No match' means the name never appears as a string literal in the engine source.

## Hm...rbxl

- Instances: **187,244** across **128** classes
- Scripts: **1075** (46,074 lines), by class {'LocalScript': 5, 'Script': 1070}
- Scripts by top-level container: {'Workspace': 1053, 'StarterGui': 17, 'StarterPlayer': 3, 'ServerScriptService': 2}
- Scripts with empty Source (bytecode-only or stripped): **0**
- Unique asset ids referenced: **488** {'Animation.AnimationId': 10, 'Decal.Texture': 69, 'ImageLabel.Image': 1, 'MeshPart.MeshId': 10, 'MeshPart.TextureID': 15, 'ParticleEmitter.Texture': 3, 'Sound.SoundId': 38, 'SpecialMesh.MeshId': 55, 'SpecialMesh.TextureId': 75, 'Texture.Texture': 3, 'UnionOperation.AssetId': 224}

### Most common classes

`Pose` x39571, `IntValue` x39419, `Part` x33128, `UnionOperation` x19655, `Model` x8937, `Folder` x6575, `CylinderMesh` x6556, `Keyframe` x6115, `BlockMesh` x5030, `StringValue` x4429, `SpecialMesh` x4375, `Weld` x3301, `ClickDetector` x1467, `WedgePart` x1430, `Script` x1070, `CFrameValue` x826, `Sound` x684, `ParticleEmitter` x463, `TextLabel` x410, `SurfaceGui` x407, `Attachment` x346, `Decal` x330, `SpotLight` x319, `BoolValue` x289, `MeshPart` x235

### Classes in the map with no mention in engine source

| Name | Count |
|---|---|
| `Rotate` | 229 |
| `BodyGyro` | 131 |
| `BodyPartDescription` | 96 |
| `ManualWeld` | 23 |
| `BindableEvent` | 21 |
| `HumanoidDescription` | 16 |
| `AccessoryDescription` | 14 |
| `Glue` | 13 |
| `BindableFunction` | 8 |
| `BodyPosition` | 6 |
| `Configuration` | 5 |
| `WorldModel` | 5 |
| `AssetService` | 1 |
| `BodyAngularVelocity` | 1 |
| `BubbleChatConfiguration` | 1 |
| `CSGDictionaryService` | 1 |
| `ChannelTabsConfiguration` | 1 |
| `ChatInputBarConfiguration` | 1 |
| `ChatWindowConfiguration` | 1 |
| `CookiesService` | 1 |
| `GamePassService` | 1 |
| `InsertService` | 1 |
| `LodDataService` | 1 |
| `LuaWebService` | 1 |
| `MaterialService` | 1 |

### Services used by scripts but not handled by `GetService`

| Name | Count |
|---|---|
| `InsertService` | 51 |
| `KeyframeSequenceProvider` | 1 |

### Methods called by scripts with no literal match in engine source

(user-defined methods are excluded; some may be false positives)

| Name | Count |
|---|---|
| `SetDesiredAngle` | 64 |
| `LoadAsset` | 51 |
| `IsUserFeatureEnabled` | 8 |
| `GetScale` | 8 |
| `GetHumanoidDescriptionFromUserId` | 1 |
| `ApplyDescription` | 1 |
| `RegisterKeyframeSequence` | 1 |

### Signals connected by scripts with no literal match

| Name | Count |
|---|---|
| `MoveToFinished` | 15 |

### `Instance.new` classes with no match

| Name | Count |
|---|---|
| `Explosion` | 4 |
| `Smoke` | 4 |

### Standard-library functions with no match

_none found_


## some game.rbxl

- Instances: **6,973** across **116** classes
- Scripts: **17** (2,486 lines), by class {'LocalScript': 13, 'ModuleScript': 2, 'Script': 2}
- Scripts by top-level container: {'ServerStorage': 12, 'StarterPlayer': 3, 'ReplicatedStorage': 1, 'ServerScriptService': 1}
- Scripts with empty Source (bytecode-only or stripped): **0**
- Unique asset ids referenced: **254** {'Animation.AnimationId': 8, 'Decal.Texture': 37, 'MeshPart.MeshId': 46, 'MeshPart.TextureID': 11, 'ParticleEmitter.Texture': 1, 'ShirtGraphic.Graphic': 2, 'Sky.SkyboxBk': 1, 'Sky.SkyboxDn': 1, 'Sky.SkyboxFt': 1, 'Sky.SkyboxLf': 1, 'Sky.SkyboxRt': 1, 'Sky.SkyboxUp': 1, 'Sound.SoundId': 2, 'SpecialMesh.MeshId': 44, 'SpecialMesh.TextureId': 25, 'Texture.Texture': 1, 'UnionOperation.AssetId': 72}

### Most common classes

`Part` x2559, `SpecialMesh` x1466, `Attachment` x448, `UnionOperation` x303, `MeshPart` x285, `Model` x216, `Weld` x184, `Decal` x179, `Motor6D` x169, `WeldConstraint` x169, `Vector3Value` x133, `BodyPartDescription` x102, `StringValue` x95, `AccessoryDescription` x92, `PointLight` x75, `CFrameValue` x54, `ManualWeld` x32, `ParticleEmitter` x27, `Shirt` x23, `Accessory` x21, `TextButton` x21, `ObjectValue` x20, `Configuration` x18, `Humanoid` x18, `Texture` x18

### Classes in the map with no mention in engine source

| Name | Count |
|---|---|
| `BodyPartDescription` | 102 |
| `AccessoryDescription` | 92 |
| `ManualWeld` | 32 |
| `Configuration` | 18 |
| `HumanoidDescription` | 17 |
| `CharacterMesh` | 15 |
| `ShirtGraphic` | 2 |
| `Snap` | 2 |
| `AnimationController` | 1 |
| `AssetService` | 1 |
| `BubbleChatConfiguration` | 1 |
| `CSGDictionaryService` | 1 |
| `ChannelTabsConfiguration` | 1 |
| `ChatInputBarConfiguration` | 1 |
| `ChatWindowConfiguration` | 1 |
| `CookiesService` | 1 |
| `GamePassService` | 1 |
| `InsertService` | 1 |
| `LodDataService` | 1 |
| `LuaWebService` | 1 |
| `MaterialService` | 1 |
| `NonReplicatedCSGDictionaryService` | 1 |
| `PermissionsService` | 1 |
| `PlayerEmulatorService` | 1 |
| `ProcessInstancePhysicsService` | 1 |

### Services used by scripts but not handled by `GetService`

_none found_

### Methods called by scripts with no literal match in engine source

(user-defined methods are excluded; some may be false positives)

| Name | Count |
|---|---|
| `SetDesiredAngle` | 8 |
| `SetCore` | 2 |
| `GetHumanoidDescriptionFromUserId` | 2 |
| `ScaleTo` | 1 |
| `ApplyDescription` | 1 |
| `ReserveServer` | 1 |
| `CreateHumanoidModelFromDescription` | 1 |
| `GetUserIdFromNameAsync` | 1 |
| `AddAccessory` | 1 |

### Signals connected by scripts with no literal match

_none found_

### `Instance.new` classes with no match

| Name | Count |
|---|---|
| `BindableFunction` | 1 |

### Standard-library functions with no match

_none found_

