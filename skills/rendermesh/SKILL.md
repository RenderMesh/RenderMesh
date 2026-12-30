---
name: rendermesh
description: Integrate RenderMesh in Java or Kotlin Fabric mods. Use for 3D assets, client rendering, persistent multiplayer models, chunk lifecycle, player interactions, animation, physical motion, hitboxes, projectiles and cloth.
---

# RenderMesh for mod authors

Work in the consuming mod. Check its resolved RenderMesh JAR, Fabric
entrypoints, asset paths and level lifecycle. Follow the project's existing
build system.

## Identify the available API

The Maven group is `io.github.rendermesh`, the JVM package is
`io.github.micheanl.rendermesh`, and the Fabric mod ID is `rendermesh`.
Published and development JARs can have identical filenames.
[Check the classes and methods](references/versions.md) before generating calls.

- Published 0.2.3 uses ABI 6. It supports CPU loading, the model DSL, batch
  rendering, animation, simulation and collision queries.
- The current development build uses ABI 8 and world protocol v2. ABI 7
  supported multiplayer without persistent handles or targeting. Check actual
  methods and keep the Java, Kotlin and native code from one build.

## Choose the owner

1. **Saved or interactive world object**
   Follow the [world object guide](references/world-objects.md). Register
   behavior once in common code. Use a stable per-level key and let the
   library restore the object and manage chunk sleep. Call `close()` only
   for deliberate removal.
2. **Shared game object**
   Use the [multiplayer guide](references/multiplayer.md) and the
   [Kotlin](examples/MultiplayerExample.kt) or
   [Java](examples/MultiplayerJavaExample.java) example. Spawn once on the
   server thread. Let RenderMesh maintain the clients, collisions and animation
   clock. Keep the returned handle and close it when the object goes away.
3. **Client decoration**
   Use [Kotlin](examples/RenderMeshExample.kt) or
   [Java](examples/RenderMeshJavaExample.java) for a single local placement.
   Advance playback in seconds. Close it on the render thread. For many copies
   sharing a pose, [share a batch](references/versions.md).
4. **Custom simulation or existing transport**
   Use the [low-level collision guide](references/collisions.md) and
   [manual body example](examples/CollisionExample.kt). Give each collider and
   physics step exactly one owner.
5. **Inspection**
   Load the asset with `RenderAPI().load(path).use { ... }` or Java
   try-with-resources. Read the actual clip names. Retain adjacent buffers,
   materials and textures.

## Verify the integration

Compile against the consumer's dependency graph. Exercise loading without
graphics. For multiplayer, verify late join, a moving body, one projectile
impulse, tracking changes, dimension changes and removal. Ensure dedicated
server code never imports client rendering classes. Keep gameplay decisions on
the server.

Follow the host's launch policy. Use disposable worlds. Report which paths ran
in game, passed without a client, or only compiled. Keep private assets, world
data and credentials out of examples.
