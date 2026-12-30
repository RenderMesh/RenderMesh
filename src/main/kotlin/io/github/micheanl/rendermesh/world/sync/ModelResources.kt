package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.bootstrap.resolveModelResource
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.material.PbrFormat
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import net.minecraft.resources.Identifier

internal class MissingModelResource(id: Identifier) : IllegalArgumentException("Missing model $id")
internal class ModelResourceMismatch(id: Identifier) : IllegalArgumentException("Resource mismatch for $id")

internal class ModelResources(
    private val loader: RenderAPI,
    private val open: (Identifier) -> InputStream?,
) {
    private val hashes = mutableMapOf<Identifier, String>()
    private val absent = mutableSetOf<Identifier>()

    fun load(id: Identifier, pbr: PbrFormat? = PbrFormat.OLD_PBR): Model {
        if (id in absent) throw MissingModelResource(id)
        val files = sortedMapOf<String, MessageDigest>()
        val model = loader.load(id.toString(), pbr) { name ->
            val path = resolveModelResource(id, name)
            val stream = open(path)
            if (stream == null && path == id) {
                absent.add(id)
                throw MissingModelResource(id)
            }
            stream?.let {
                val digest = MessageDigest.getInstance("SHA-256")
                files[path.toString()] = digest
                DigestInputStream(it, digest)
            }
        }
        val manifest = MessageDigest.getInstance("SHA-256")
        for ((name, digest) in files) {
            manifest.update(name.toByteArray())
            manifest.update(0.toByte())
            manifest.update(digest.digest())
        }
        hashes[id] = HexFormat.of().formatHex(manifest.digest())
        return model
    }

    fun fingerprint(id: Identifier) = hashes[id]

    fun reload() {
        absent.clear()
        loader.invalidateResources()
    }
}

internal fun ModelRecord.requireResource(actual: String?) {
    if (identity.fingerprint != null && actual != identity.fingerprint) throw ModelResourceMismatch(asset)
}

internal fun ModelRecord.proxyBoxes(): List<Aabb> {
    if (!appearance.visible) return emptyList()
    val p = placement.position
    if (collision.boxes.isNotEmpty()) return collision.at(p)
    return targets.zones.map { it.box.moved(p.x, p.y, p.z) }
}
