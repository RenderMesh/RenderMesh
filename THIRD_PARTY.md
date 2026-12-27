# Third-party software and artwork

## Native library

The [native library notices](src/main/resources/META-INF/licenses/native-notices.txt) cover Rust dependencies and bundled components, including meshoptimizer, Basis Universal and Zstandard. The notices also ship inside the RenderMesh JAR.

## Preview editor

The preview editor uses Combine 0.0.1, its Minecraft 26.4 backend, and the Blackstone and Blackstone Vanilla themes by fifth_light and the TouchController contributors. These components are licensed under [LGPL-3.0-or-later](preview/dependencies/runtime/META-INF/licenses/Combine-LGPL-3.0.txt). The [GPL v3 text](preview/dependencies/runtime/META-INF/licenses/GPL-3.0.txt) is included alongside it.

The build extracts eight runtime JARs from the pinned [TouchController 0.3.2 Fabric distribution](https://modrinth.com/mod/U7KwGAnT/version/KrpgyGBV). The full TouchController mod is not bundled. The [corresponding source archive](https://github.com/TouchController/TouchController/archive/ced9e6ba9eb99125f42dd3adac207cdf00ba8f4e.tar.gz) includes the Combine modules and their build files.

To use a modified Combine build, extract that Fabric distribution, replace the relevant files under `META-INF/jars/` with your rebuilt modules, and create a `BUILD.bazel` at the extraction root containing `exports_files(glob(["META-INF/jars/*.jar"]))`. Run `bazel build --override_repository=combine=/absolute/path/to/extraction //preview:editor` with the modified directory.

The runtime also includes AndroidX Collection, Compose Runtime, Kotlinx Collections Immutable and Universal Tween Engine. See the [version and attribution list](preview/dependencies/runtime/META-INF/licenses/Combine-NOTICE.txt) and [Apache 2.0 license](preview/dependencies/runtime/META-INF/licenses/Apache-2.0.txt). The JetBrains Kotlin Compose compiler plugin is used only at build time ([license](preview/dependencies/compiler/compose-compiler-plugin-LICENSE.txt), [notice](preview/dependencies/compiler/compose-compiler-plugin-NOTICE.txt)).

## Screenshot credits

The comparison images pair two offscreen captures of the same scene in Minecraft 26.4.1. The left side uses RenderMesh world lighting with external shader packs disabled. The right side uses [BSL Shaders](https://modrinth.com/shader/bsl-shaders) v10.1.10 through [Iris](https://github.com/IrisShaders/Iris). The camera, placement and time setting match within each pair. A diagonal divider marks the split.

The [Khronos glTF Sample Assets](https://github.com/KhronosGroup/glTF-Sample-Assets) below were scaled and placed in custom outdoor Minecraft sets. The table lists selected glTF extensions declared by each source asset. Shader packs can interpret those materials differently. Credits are under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) except where indicated. The repository contains the screenshots only.

| Model | Selected extensions | Credits |
| --- | --- | --- |
| [Concept car](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/6927e3f720516e33929f0361d564a2c075f4b3d2/Models/CarConcept) | `KHR_materials_clearcoat`<br>`KHR_materials_transmission` | Eric Chadwick, Darmstadt Graphics Group, 2024. Model and textures. |
| [Abalone shell](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/6927e3f720516e33929f0361d564a2c075f4b3d2/Models/IridescenceAbalone) | `KHR_materials_iridescence` | Abby Crawford, 2015. Materials by Eric Chadwick, 2023. |
| [Stained glass](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/6927e3f720516e33929f0361d564a2c075f4b3d2/Models/StainedGlassLamp) | `KHR_materials_transmission`<br>`KHR_materials_ior`<br>`KHR_materials_volume`<br>`KHR_materials_clearcoat` | Eric Chadwick, Wayfair, 2021. |
| [Brushed copper](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/6927e3f720516e33929f0361d564a2c075f4b3d2/Models/AnisotropyBarnLamp) | `KHR_materials_anisotropy`<br>`KHR_materials_clearcoat` | Eric Chadwick, Wayfair, 2023. |
| [Chronograph](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/6927e3f720516e33929f0361d564a2c075f4b3d2/Models/ChronographWatch) | `KHR_materials_transmission`<br>`KHR_materials_variants` | Based on [Chronograph Watch by graphiccompressor](https://skfb.ly/oAsPA). Model and textures by Eric Chadwick, Darmstadt Graphics Group, 2025. |
| [Backlit leaves](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/6927e3f720516e33929f0361d564a2c075f4b3d2/Models/DiffuseTransmissionPlant) | `KHR_materials_diffuse_transmission` | Original asset by Rico Cilliers, 2021 ([CC0](https://creativecommons.org/publicdomain/zero/1.0/)). Materials and animation by Eric Chadwick, Darmstadt Graphics Group, 2024. |
| [Leather upholstery](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/6927e3f720516e33929f0361d564a2c075f4b3d2/Models/SheenWoodLeatherSofa) | `KHR_materials_sheen`<br>`KHR_materials_specular` | Original asset by Fran Calvente, 2021 ([CC0](https://creativecommons.org/publicdomain/zero/1.0/)). Improvements by Eric Chadwick, Darmstadt Graphics Group, 2024. |

Khronos, glTF, 3D Commerce and DGG marks remain the property of their respective owners. Minecraft scenery and game textures belong to their respective owners.

## README badges

[Shields.io](https://shields.io/) renders the badges. The GitHub, Kotlin and Rust marks come from [Simple Icons](https://simpleicons.org/) and belong to their respective owners.
