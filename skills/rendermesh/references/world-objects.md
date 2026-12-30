# Persistent and interactive objects

Use the current development revision on both sides. Check for
`WorldModels.getOrSpawn` and `SyncedModel.behavior` before using these calls.
The earlier ABI 7 build provided live synchronization only.

## Place once and restore

Pick the [Kotlin gate](../examples/GateExample.kt) or
[Java gate](../examples/GateJavaExample.java). They demonstrate the same
behavior ID. Install one implementation during common mod initialization,
before worlds load. Keep its registration alive. The example needs a gate
asset with a joint named `panel` and a clip named `Open`.

- Give each logical object a stable namespaced key such as `demo:west_gate`.
  Keys are unique within a level. Keep the resource ID separate from the key.
- Call `level.persistentModel(key, resource, at) { ... }` in Kotlin or
  `WorldModels.getOrSpawn(level, key, resource, at, setup)` in Java. The setup
  runs once for a new object. A lookup keeps any restored pose or position.
- Use `persistent(key)` on an existing handle to opt in or `persistent()` to
  generate a key. Record `persistentId` if other game data refers to it.
  Numeric runtime IDs can change after a restart.
- Bind gameplay listeners in the registered behavior. The save stores the
  behavior key. Closures, player references and mod-specific inventory data
  belong to the mod. Keep the binding free of one-time placement effects.
- Read `WorldModels.find(level, key)` on the server thread.
  `temporary()` stops saving the object. `close()` removes it on the next
  save. Let the library handle chunk unload and world shutdown.

## Targeting

`onInteract`, `onAttack` and `onPick` handle use, attack and pick-block input.
A listener without a part targets the body. For a named target, use a joint
with weighted vertices, a mesh part, or `part(name, localAabb)`. Explicit boxes
are in model coordinates and move with the root. Joint regions follow the
animated pose. A pick region adds no solid geometry by itself.

Use `event.player`, `event.model`, `event.part`, `event.position` and
`event.normal` inside the server callback. RenderMesh checks the player's
current sightline, reach, world, tracked object, obstruction and interaction
permissions. Apply your own ownership, cooldown, cost and damage rules before
mutating gameplay state. An attack listener does not assign a health pool.

`WorldModels.target(player, action)` queries a server target.
`ClientModels.target(action)` is for client-only presentation. Gameplay
decisions stay on the server. Do not send transforms from clients.

## Unload and failure cases

An object sleeps when required chunks are absent. Its clock stops and it
leaves the collision and tracking sets. Check `isSleeping` on its live handle.
Test a negative chunk boundary, an impulse toward missing terrain, unloading
during an animation and deleting a sleeping object.

Check `WorldModels.unresolved(level)` for retained objects. Fix the missing
asset or behavior, then call `WorldModels.retry(level)` on the server thread.
It returns the keys that still cannot load. A broken archive is protected
against replacement. Inspect logs and restore a known-good backup in a
disposable copy before touching a live save.

For validation, join a second client late. Click the intended moving part,
place a wall in front of it and try again. Restart both clients and the
server, check the saved object and its callbacks, explicitly remove it, save
again and confirm the next restart stays empty.
