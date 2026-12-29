---
name: rendermesh
description: Integrate RenderMesh into a developer's Java or Kotlin Fabric mod. Use for importing models, drawing world instances, animation, model lifetimes, solid hitboxes, dropped items, player movement, projectile impacts, rigid bodies, cloth and collision testing. Check the installed JAR before generating calls.
---

# RenderMesh for mod authors

Work in the consuming mod. Read its build file, Fabric metadata and lifecycle code. Keep the project's build system and existing client/server split.

## Identify the actual API

The Maven coordinate starts with `io.github.rendermesh`. The JVM import prefix is `io.github.micheanl.rendermesh`. The Fabric mod ID is `rendermesh`. Check the resolved artifact or checkout, especially for locally built JARs that still use a release filename.

- **Published 0.2.3** supports `RenderAPI.load`, `RenderDSL.model`, `RenderScene.upload`, `ModelBatch.instance`, animation, simulation and collision queries. Start with [the stable API](references/versions.md).
- **Development build** adds `PlacedModel`, `CollisionField`, `WorldCollisions`, `ModelCollisions` and `PhysicsBody`. Check the classes exist before using the examples. Keep the JVM and native code from the same build. A released 0.2.3 native library uses ABI 6, while these extensions require ABI 7.

## Choose an integration

1. For file inspection, use `RenderAPI().load(path).use { ... }` or Java try-with-resources. Test a real asset and inspect the actual animation names. Retain its sibling buffers and textures.
2. For a single client object, use [Kotlin](examples/RenderMeshExample.kt) or [Java](examples/RenderMeshJavaExample.java). Place it once after the level becomes available. Advance animation in seconds. Close it on the render thread when the level unloads. For many copies, share a batch and use the [instancing pattern](references/versions.md).
3. For a physical object, start with [CollisionExample.kt](examples/CollisionExample.kt) and [the collision guide](references/collisions.md). Choose the side that owns simulation before adding callbacks. Keep server simulation independent of the graphics device.
4. For repeated sweeps through unchanged boxes, prepare a `CollisionField` once. Rebuild after geometry changes. Query the level directly for changing block shapes.

## Verify from the caller

Compile using the consuming project's real dependency graph. Exercise CPU loading separately from GPU placement. Check cleanup on level change, a missing file, an unknown clip and a missing texture. For collision changes, test a thin obstacle, a fast projectile, an intervening vanilla block, removal of the collider and two different dimensions.

Follow the host's launch policy. Report which behaviors were measured in a game, tested on the JVM, or only compiled. Keep world tests in a disposable save. Never include user models, authentication tokens or private world data in generated examples.
