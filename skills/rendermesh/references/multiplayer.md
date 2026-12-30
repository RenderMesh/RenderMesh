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

Change the returned handle only on the server thread. Plain spawns are
temporary. Use the [persistent object guide](world-objects.md) for stable
keys, saved behavior, targeting and chunk ownership.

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

Use `WorldModels.canSync(player)` after play negotiation. The v2 clientbound
channel carries a model ID, resource fingerprint when available and state.
Clients missing the protocol receive vanilla display markers for visible
obstacles. They cannot send RenderMesh actions.

Only client code should import `world.client.ClientModels`. Use
`snapshot(id)`, `snapshot(key)` or `snapshots()` on the client thread.
`status(id)` distinguishes pending, ready, missing, mismatched and invalid
assets. `hasFallback(id)` reports a visible collision marker. Reload the
matching resource pack to retry. A null `resourceHash` means the server
could not supply its own fingerprint. Keep required assets on both sides.

The library sends lossless deltas or a full frame when cheaper. Default
delivery keeps full rate. For a measured bottleneck, consider
`WorldModels.configureSync(level, SyncPolicy(...))` for optional secondary
motion. Tune `deformationBytesPerTick`, `fullRateDistance` and
`distantInterval`. The byte limit is a per-viewer soft budget for deformation
data. Initial states, collisions, interactive models and teleports have
priority. A large indivisible update can borrow from future ticks.

Verify two players at the same server tick. Remove an object while one player
is out of range. Re-enter and check that neither graphics nor collision
returns. Exercise pack reload, a deliberately mismatched dependency,
and an unknown clip. Compile-only evidence does not establish game behavior.
