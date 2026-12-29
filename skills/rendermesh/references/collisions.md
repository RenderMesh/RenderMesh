# World interactions on the development build

## Who owns the object?

For a shared model, prefer [server-owned world models](multiplayer.md). A
managed physics body automatically receives projectile momentum and sends its
state to tracking clients.

The low-level calls below register geometry in one level only. Use them for
custom simulation or when a mod already manages transport. Register gameplay
solids on the server thread. Supply the same geometry on the client for player
prediction and close both registrations on removal.

| Task | Entry point | Contract |
| --- | --- | --- |
| Block shapes | `WorldCollisions(level).boxes(area)` | Loaded block geometry and registered solids. Optional entity collisions follow Minecraft's collidable-entity filter. |
| Sweep | `world.move(box, delta)` | Returns permitted displacement. Apply it once. Inspect `world.solver` before the next query. |
| Solid obstacle | `ModelCollisions.register(level, box)` | Returns a handle. Update or close it on the owning level's thread. |
| Compound hitbox | `ModelCollisions.register(level, rig)` | Call `rig.place(root, pose)` first. Update after animation. Only solid boxes participate. |
| Projectile response | `collider.restitution` | Zero absorbs an incoming hit. Values up to one request a rebound. |
| Physical motion | `PhysicsBody(world, local, mass, handle)` | Position in blocks, velocity in blocks per second, elapsed time in seconds. |
| Rigid bodies and cloth | `world.update(simulation, root, dt, area)` | Supply a conservative region covering the simulated parts and their travel. |

`PlacedModel.worldBounds()` encloses the transformed rest mesh. It is
conservative under rotation. It cannot describe individual animated limbs. Use
`ModelHitboxes.measure(model)` and a posed `CollisionRig` for finer contacts.
Avoid including an object's own registration in its sweep. Set `world.ignored`
or pass the handle to `PhysicsBody`.

## Impact handling

The [server example](../examples/CollisionExample.kt) handles a projectile
impulse and a sound/particle burst. The listener receives the entity, contact
point, outward normal, incoming movement in blocks per tick and a projectile
flag. `PhysicsBody.impact` converts a projectile's input to blocks per second.
Assign impulses explicitly to avoid treating every brush against the object as a
hit.

For a manual client placement, call `placed.collideIn(clientLevel)` once. Its
handle follows `moveTo` and `moveBy`. Call `placed.syncBounds()` after editing
the transform directly. Closing the placement removes the handle.

A dropped item is an entity. An item in a player's inventory has no independent
world volume. Normal entity movement and the vanilla projectile sweep paths are
covered. Teleportation, spectators, noclip and custom projectiles that bypass
those paths require their own integration. Choose short local queries and check
unloaded chunks at world boundaries.
