<h1 align="center">
  <img src="src/main/resources/assets/rendermesh/icon.png" alt="" width="88"><br>
  RenderMesh
</h1>

<div align="center">

**A 3D rendering library for Minecraft with a Rust core and a Kotlin API.**

<p align="center">
  <a href="https://github.com/RenderMesh/RenderMesh/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/RenderMesh/RenderMesh/build.yml?branch=main&amp;label=build&amp;style=flat-square&amp;logo=github&amp;logoColor=white" alt="GitHub Actions build status"></a>
  <a href="https://www.minecraft.net/"><img src="https://img.shields.io/badge/Minecraft-26.4.1-4b9a32?style=flat-square" alt="Minecraft 26.4.1"></a>
  <a href="https://fabricmc.net/"><img src="https://img.shields.io/badge/Fabric-0.20.1-007ec6?style=flat-square" alt="Fabric Loader 0.20.1"></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/Kotlin-2.5.0-8255d6?style=flat-square&amp;logo=kotlin&amp;logoColor=white" alt="Kotlin 2.5.0"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-3e9b23?style=flat-square" alt="MIT License"></a>
  <br>
  <a href="src/main/kotlin/io/github/micheanl/rendermesh/render/backend/vulkan"><img src="https://img.shields.io/badge/Vulkan-mesh%20shaders-bc3046?style=flat-square" alt="Vulkan mesh shaders"></a>
  <a href="src/main/kotlin/io/github/micheanl/rendermesh/render/backend/compute/GlCompute.kt"><img src="https://img.shields.io/badge/OpenGL-compute-0079be?style=flat-square" alt="OpenGL compute shaders"></a>
  <a href="https://rust-lang.org/"><img src="https://img.shields.io/badge/Rust-1.100.1-c85b32?style=flat-square&amp;logo=rust&amp;logoColor=white" alt="Rust 1.100.1"></a>
  <a href="https://dev.java/"><img src="https://img.shields.io/badge/Java-25-db7117?style=flat-square" alt="Java 25"></a>
  <a href="https://bazel.build/"><img src="https://img.shields.io/badge/Bazel-9.4.0-0a926b?style=flat-square" alt="Bazel 9.4.0"></a>
</p>

[Rendering](#rendering) · [Showcase](#showcase) · [Formats](#supported-formats)
· [Kotlin API](#kotlin-api) · [Wiki](https://github.com/RenderMesh/RenderMesh/wiki) · [AI skill](skills/rendermesh/SKILL.md)

</div>

<p align="center"><strong>Left</strong> · RenderMesh with shader packs off &nbsp; / &nbsp; <strong>Right</strong> · BSL through Iris</p>

![Red concept car in a paved motor court with matching views of its clearcoat and reflections](.github/readme/concept-car.jpg)

RenderMesh brings animated models into Minecraft worlds, from a single item held in a player's hand to a scene with thousands of instances. The Rust core decodes assets and prepares geometry. The Kotlin API connects models, materials and animation to Minecraft's renderer.

Get the RenderMesh Fabric JAR from
[Releases](https://github.com/RenderMesh/RenderMesh/releases/latest)
or the library and sources from
[GitHub Packages](https://github.com/orgs/RenderMesh/packages?repo_name=RenderMesh).

## Rendering

### Vulkan mesh shaders

RenderMesh groups triangles into **meshlets**. Each [indexed meshlet](src/main/rust/bake/meshlets.rs) holds up to 64 vertices and 96 triangles. On supported Vulkan devices, the [mesh shader](src/main/resources/assets/rendermesh/shaders/core/meshlet.vsh) tests the bounds of each static meshlet against the camera's view. A group outside the view emits no triangles.

A moving joint can bring a sleeve into view even when its original bounds are offscreen. RenderMesh skips that static bounds test for skinned meshes, morph targets and dynamically deformed surfaces.

> [!IMPORTANT]
> **Mesh shaders are optional.** In `AUTO` mode, RenderMesh checks Vulkan support for `VK_EXT_mesh_shader`, buffer limits, mesh layout and batch size. Other draws use the standard vertex pipeline.

### Instancing and animation

[GPU instancing](src/main/kotlin/io/github/micheanl/rendermesh/scene/ModelBatch.kt) lets a batch share geometry and animation state. Each instance keeps its own transform, tint, visibility and lighting. The [GPU pose cache](src/main/kotlin/io/github/micheanl/rendermesh/render/animation/GpuPoseCache.kt) can reuse deformed vertices across instances and rendering passes until the skeleton pose or morph weights change.

For models with physics data, [rigid bodies and cloth](src/main/kotlin/io/github/micheanl/rendermesh/simulation/ModelSimulation.kt) add secondary motion. A character can stop moving while a coat continues to swing. RenderMesh can run [compute shaders](src/main/kotlin/io/github/micheanl/rendermesh/render/backend/compute/ComputeProgram.kt) for physics on both Vulkan and OpenGL.

## Showcase

The car above uses `KHR_materials_clearcoat` for its paint and `KHR_materials_transmission` for its windows. Each comparison keeps the model, camera and time of day fixed. [Explore the glTF extensions in each scene.](THIRD_PARTY.md#screenshot-credits)

<table>
<tr>
<td width="50%" valign="top">
<img src=".github/readme/abalone.jpg" alt="Mother-of-pearl shell catching sunlight between two palm islands"><br>
<strong>Iridescence</strong><br>
Follow the green and violet highlights across the inside of an abalone shell in a tidal pool.
</td>
<td width="50%" valign="top">
<img src=".github/readme/stained-glass.jpg" alt="Stained glass lampshade above a courtyard pool, framed by arched windows"><br>
<strong>Transmission and volume</strong><br>
A stained glass lamp sits between two pools in a chapel courtyard. Look through the colored panes toward the arches.
</td>
</tr>
<tr>
<td width="50%" valign="top">
<img src=".github/readme/brushed-copper.jpg" alt="Copper barn lamp mounted on an outdoor foundry pier"><br>
<strong>Anisotropy</strong><br>
On this foundry lamp, the brushed copper finish stretches a highlight across the curved shade.
</td>
<td width="50%" valign="top">
<img src=".github/readme/chronograph.jpg" alt="A chronograph on a dark plinth in a copper and quartz clock square"><br>
<strong>Glass and metal</strong><br>
The crystal, dial and case of a chronograph reflect the copper and quartz of the clock square.
</td>
</tr>
<tr>
<td width="50%" valign="top">
<img src=".github/readme/foliage.jpg" alt="Light passing through patterned leaves in a ruined jungle temple"><br>
<strong>Diffuse transmission</strong><br>
Sunlight passes through the thin leaves of a plant on the steps of a rainforest temple.
</td>
<td width="50%" valign="top">
<img src=".github/readme/leather-sofa.jpg" alt="A carved leather sofa with patterned cushions on a riverside terrace"><br>
<strong>Sheen and specular highlights</strong><br>
Compare the soft sheen of the woven cushions with the narrow highlights on the curved leather arms.
</td>
</tr>
</table>

The built-in lighting system supports sunlight, moonlight, shadows, reflections and emissive materials. RenderMesh can also light models from an HDR environment map or integrate with [Iris](https://github.com/IrisShaders/Iris) and [Aetherium](https://github.com/HighDelay/aetherium).

## Supported formats

RenderMesh includes **16 built-in readers** for **17 model file extensions**.

| Asset family | File extensions |
| --- | --- |
| Minecraft Java block and item models | `.json` |
| Minecraft Bedrock geometry | `.geo.json`, `.bedrock.json` |
| Blockbench projects | `.bbmodel` |
| glTF 2.0 and avatars | `.gltf`, `.glb`, `.vrm` |
| MikuMikuDance | `.pmd`, `.pmx` |
| Scene and mesh interchange | `.obj`, `.fbx`, `.dae`, `.3ds` |
| Geometry and 3D printing | `.stl`, `.3mf`, `.ply`, `.off` |

> [!NOTE]
> **The longest suffix wins.** `chair.geo.json` selects the Bedrock reader, while `chair.json` goes to the Java model reader. Matching ignores case.

Keep referenced files in their original folders, including OBJ material libraries (`.mtl`), external glTF buffers and textures. Animation, skinning and material support vary by format.

The glTF reader supports Draco and Meshopt geometry compression. Texture inputs include PNG, JPEG, WebP, TGA, Netpbm and supported KTX2/Basis Universal images.

## Kotlin API

[RenderAPI](src/main/kotlin/io/github/micheanl/rendermesh/RenderAPI.kt) loads assets and reports supported extensions. [RenderDSL](src/main/kotlin/io/github/micheanl/rendermesh/RenderDSL.kt) builds models and materials in code. Both live in the same package.

```kotlin
import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.RenderDSL
import java.nio.file.Path

fun main() {
    val api = RenderAPI()
    println(api.extensions.sorted())

    api.load(Path.of("BoomBox.glb")).use { model ->
        println(model.mesh.triangleCount)
    }

    val steel = RenderDSL.material("Steel") {
        pbr {
            metallic = 1f
            roughness = 0.24f
        }
    }
    println(steel.name)
}
```

For the [Khronos BoomBox sample](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/BoomBox/glTF-Binary), the API reports 6,036 triangles. The `use` block releases the model when the block exits.

## Development branch

> [!NOTE]
> The following APIs are in development. The published 0.2.3 library uses ABI 6. Build the JVM and Rust parts together for ABI 8 and world protocol v2.

### Multiplayer

Spawn once on the server thread. RenderMesh sends the current state to tracking players, including newcomers. The server advances the animation clock, resolves collisions and applies projectile impulses.

```kotlin
import io.github.micheanl.rendermesh.world.spawnModel
import net.minecraft.server.level.ServerLevel

fun spawnCart(level: ServerLevel) = level.spawnModel("demo:models/cart.glb", 8.0, 64.0, 12.0) {
    play("Roll")
    physics(mass = 3.0, rebound = 0.2)
}
```

Use your model's ID and clip name. Package the asset on both sides. Keep the returned handle and call `close()` when removing the cart. The library also supports animated hitboxes, rigid rigs and cloth. See the [multiplayer guide](https://github.com/RenderMesh/RenderMesh/wiki/Multiplayer) and the compiled [Kotlin](skills/rendermesh/examples/MultiplayerExample.kt) and [Java](skills/rendermesh/examples/MultiplayerJavaExample.java) examples.

### Persistent world objects

Give a model a stable key with `persistent("demo:west_gate")`. When required chunks unload, RenderMesh suspends physics and animation. Loading the level restores the saved pose and registered behavior.

Bind use, attack and pick actions to the body or a named part. The server checks reach, visibility and obstruction. A missing or mismatched client asset gets a visible marker over its solid geometry.

See the [persistent gate](https://github.com/RenderMesh/RenderMesh/wiki/World-Objects) in [Kotlin](skills/rendermesh/examples/GateExample.kt) and [Java](skills/rendermesh/examples/GateJavaExample.java), and the [interaction guide](https://github.com/RenderMesh/RenderMesh/wiki/Interactions).

### Client placement and custom physics

For a local decoration, call `RenderAPI().placeResource(id, x, y, z)` on the render thread. Advance its animation with `advance(elapsedSeconds)` and close it on that thread. See the [Kotlin](skills/rendermesh/examples/RenderMeshExample.kt) and [Java](skills/rendermesh/examples/RenderMeshJavaExample.java) examples.

For manual collision registration and simulation, see [CollisionExample.kt](skills/rendermesh/examples/CollisionExample.kt) and [world physics](https://github.com/RenderMesh/RenderMesh/wiki/World-Physics). These low-level handles stay local to the owning level.

For AI-assisted integration, copy the entire [developer skill](skills/rendermesh/) into the consumer tool's skills directory, or give the tool [SKILL.md](skills/rendermesh/SKILL.md) and its linked examples. The examples are compiled against the public library in CI.

## Acknowledgements

- [Fabric](https://fabricmc.net/) and [Fabric Language Kotlin](https://github.com/FabricMC/fabric-language-kotlin) provide the modding platform and Kotlin runtime.
- [Khronos glTF Sample Assets](https://github.com/KhronosGroup/glTF-Sample-Assets) and the contributing artists provided the models shown above. See [screenshot credits](THIRD_PARTY.md#screenshot-credits).

## License

RenderMesh is released under the [MIT License](LICENSE).
Third-party libraries and the assets depicted in the screenshots retain
[their respective licenses](THIRD_PARTY.md).

Minecraft is a trademark of Mojang AB. This project is independent of Mojang and Microsoft.
