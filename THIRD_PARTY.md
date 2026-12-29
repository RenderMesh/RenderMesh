# Third-party software and artwork

## Native library

The [native library notices](src/main/resources/META-INF/licenses/native-notices.txt) cover Rust dependencies and bundled components, including meshoptimizer, Basis Universal and Zstandard. The notices also ship inside the RenderMesh JAR.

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
