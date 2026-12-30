# Selecting a RenderMesh API

Inspect the dependency already selected by the consuming project. For a local
JAR, list the classes and the actual public methods before choosing an example.

```sh
jar tf "$RENDERMESH_JAR" | grep -E '/(RenderAPI|PlacedModel|WorldModels|SyncedModel|ClientModels|PhysicsBody|CollisionField)\.class$'
javap -classpath "$RENDERMESH_JAR" io.github.micheanl.rendermesh.RenderAPI
```

The
[0.2.3 release](https://github.com/RenderMesh/RenderMesh/releases/tag/v0.2.3)
targets Java 25 and Minecraft 26.4.1. Its Fabric metadata specifies Loader
0.20.1 or later, Fabric API 0.170.0 or later, and Fabric Language Kotlin
1.14.4+kotlin.2.5.0 or later. The published library coordinate is
`io.github.rendermesh:rendermesh:0.2.3` on
[GitHub Packages](https://github.com/orgs/RenderMesh/packages?repo_name=RenderMesh).
Follow the caller's existing credential management.

For [managed multiplayer](multiplayer.md), look for the `world/` package and
inspect `io.github.micheanl.rendermesh.world.WorldModels` and
`io.github.micheanl.rendermesh.world.SyncedModel`. Confirm both the server and
clients use the same development revision. Keep client-only imports out of
common initializers.

For persisted objects check the method signatures in the resolved JAR.

```sh
javap -classpath "$RENDERMESH_JAR" io.github.micheanl.rendermesh.world.WorldModels
javap -classpath "$RENDERMESH_JAR" io.github.micheanl.rendermesh.world.SyncedModel
```

Look for `registerBehavior`, `getOrSpawn`, `persistent` and `onInteract`.
Use the [saved object guide](world-objects.md) for ownership rules.

## Inspect on either version

```kotlin
import io.github.micheanl.rendermesh.RenderAPI
import java.nio.file.Path

fun inspect(path: Path): List<String> =
    RenderAPI().load(path).use { model -> model.animations.map { it.name } }
```

A standalone Java process must allow native access for the module that calls
FFM. Classpath applications can use `--enable-native-access=ALL-UNNAMED`. Read
the first nested exception if native loading fails. Verify architecture, OS, the
packaged native resource and the exact JAR loaded by Fabric.

## Share a model in a scene

On the render thread, upload a loaded model once to a RenderScene that the
application actually draws. Use the same batch for instances sharing a pose.
Create separate states and batches for independently animated objects.

```kotlin
val batch = scene.upload(model)
val north = batch.instance(4.0, 64.0, 8.0)
val south = batch.instance(4.0, 64.0, 18.0)
```

Keep these owners alive while visible. Close individual instances if removed
early. Close the batch before the model after rendering has finished. A
development `PlacedModel` owns both. Its `model` and `state` are borrowed views.

For a resource-pack model on the development build, use
`RenderAPI().placeResource("demo:models/cart.glb", x, y, z)` with an asset at
`assets/demo/models/cart.glb`. Resolve resources and place the object on the
client render thread, outside the per-frame draw loop.
