# Server-owned world models

Use this guide when the resolved development build contains
`io.github.micheanl.rendermesh.world.WorldModels`. Install matching RenderMesh
builds on both sides. The published 0.2.3 artifact lacks this API.

## One spawn per object

Use a server-side owner such as a level, block entity or encounter. Create the
model once when that owner becomes active. The
[Kotlin example](../examples/MultiplayerExample.kt) uses
`ServerLevel.spawnModel`. The
[Java example](../examples/MultiplayerJavaExample.java) uses
`WorldModels.spawn`. Both setup callbacks roll back the new model if
initialization throws.

Pass a resource ID such as `demo:models/cart.glb`. Put the file and its
dependencies under `assets/demo/models/` in a mod installed on both sides. The
server checks data resources first and then mod assets. The client uses its own
resource stack. Only the ID and live state travel over the connection. Validate
actual animation names with the loader.

Keep the `SyncedModel` reference. Change it on the server thread.
`WorldModels.find(level, id)` resolves a live ID in the owning level. Close the
handle on removal. Level unload also closes remaining handles. Save the mod's
own domain data when the object should survive a restart and spawn it again on
load. IDs are transient.

## Choose only the features the object needs

| Call | Effect |
| --- | --- |
| `moveTo(x, y, z)`, `teleport(x, y, z)` | Move the pivot in blocks. Teleport snaps the view and resets secondary simulation. |
| `rotate(yaw, pitch, roll)`, `scale(size)` | Set angles in degrees or scale. Set a uniform scale before starting secondary simulation. |
| `play(name)`, `pause()`, `resume()`, `speed(rate)`, `seek(seconds)`, `stop()` | Server clock with 20 ticks per animation second at normal speed. A one-shot holds its final pose. |
| `solid()`, `solid(box)`, `solid(parts)` | Use rest bounds or local-space boxes. An explicit shape avoids decoding a server mesh for a simple obstacle. |
| `animatedHitboxes()` | Derive a box per dominant joint from the posed model. |
| `physics()`, `impulse(x, y, z)` | Step the root on the server. This enables a solid if needed. Momentum divided by mass gives velocity in blocks per second. |
| `simulate()`, `rigidImpulse(index, point, momentum)` | Simulate authored rigid bodies and cloth. Use a world-space point. Clients apply the resulting joint transforms and cloth vertices. |
| `onImpact { hit -> ... }` | Execute effects on the server. Physical roots already receive projectile momentum. |
| `stopSimulation()`, `stopPhysics()`, `nonSolid()` | Stop secondary motion, stop root motion, or remove solids and stop root motion. |
| `visible(false)`, `tint(rgb)`, `castsShadow(false)` | Change appearance. Hidden objects keep their collision. |

## Avoid duplicate ownership

RenderMesh handles tracking, model messages, animation sampling, physics steps
and collision registration for these objects. Calling `placeResource`,
`collideIn`, `PhysicsBody.step` or `body.impact` again for the same object would
duplicate work or impulses. Existing [manual handles](collisions.md) remain
local.

Use `WorldModels.canSync(player)` after play negotiation when a mod requires
compatible players. A client without the channel receives no model packets. A
client missing a mesh can still have a solid mirror. Keep required assets on
every peer.

Only client entrypoints should import
`io.github.micheanl.rendermesh.world.client.ClientModels`. Read `snapshot(id)`,
`snapshots()` or `isLoaded(id)` on the client thread. The snapshot records the
last delivered server tick. A stationary scene can be silent. A visual transform
can interpolate while collision already matches the latest snapshot.

Verify two players against the same tick, then remove an object while a player
is out of range. Re-enter and check that neither graphics nor collision returns.
Test resource reload and an unknown clip. A successful compile alone cannot
verify network behavior.
