package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.ui.tr
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

@OptIn(ExperimentalSerializationApi::class)
internal class SnapshotFile<T : Any>(
    file: Path, private val codec: KSerializer<T>, private val json: Json = defaultJson,
) {
    private val file = file.toAbsolutePath().normalize()
    private var version: ByteArray? = null
    private var writing: CompletableFuture<Void>? = null
    private var pending = false
    val busy get() = pending || writing != null

    val backup: Path = this.file.resolveSibling("${this.file.fileName}.bak")

    fun read(validate: (T) -> Unit = {}): T? {
        if (Files.notExists(file, NOFOLLOW_LINKS)) {
            if (!busy) version = null
            return null
        }
        return decode(file, validate, remember = !busy)
    }

    private fun input(path: Path): DigestInputStream {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS))
        return DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), MessageDigest.getInstance("SHA-256"))
    }

    private fun decode(path: Path, validate: (T) -> Unit, remember: Boolean = false): T {
        val stream = input(path)
        val value = stream.buffered().use { json.decodeFromStream(codec, it) }
        validate(value)
        if (remember) version = stream.messageDigest.digest()
        return value
    }

    fun create(value: T) {
        check(!busy)
        write(value, create = true)
    }

    fun recoverTo(destination: Path, validate: (T) -> Unit = {}) {
        check(!busy)
        val target = destination.toAbsolutePath().normalize()
        require(Files.notExists(target, NOFOLLOW_LINKS))
        require(Files.isRegularFile(file, NOFOLLOW_LINKS))
        try {
            decode(file, validate)
        } catch (_: IllegalArgumentException) {
            stage(target) { restored ->
                copy(backup, restored)
                decode(restored, validate)
                Files.move(restored, target)
            }
            return
        }
        throw IllegalArgumentException(tr("snapshot.valid"))
    }

    fun changed() {
        pending = true
    }

    fun save(wait: Boolean, explicit: Boolean = false, snapshot: () -> T) {
        val job = writing
        if (job != null) {
            if (!wait && !job.isDone) return
            writing = null
            try {
                job.join()
            } catch (ex: CompletionException) {
                pending = true
                if (!wait) throw ex
            }
        }
        if (!pending) {
            if (!explicit) return
            val expected = version
            if (expected == null) create(snapshot()) else {
                val digest = input(file).use {
                    it.transferTo(OutputStream.nullOutputStream())
                    it.messageDigest.digest()
                }
                require(digest.contentEquals(expected)) { tr("snapshot.changed") }
            }
            return
        }
        val value = snapshot()
        if (wait) write(value) else writing = CompletableFuture.runAsync({ write(value) }, writer)
        pending = false
    }

    private fun write(value: T, create: Boolean = false) {
        stage(file) { next ->
            val digest = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(Files.newOutputStream(next, NOFOLLOW_LINKS), digest).buffered().use {
                json.encodeToStream(codec, value, it)
            }
            if (create || version == null) {
                Files.move(next, file)
            } else {
                stage(backup) { previous ->
                    require(copy(file, previous).contentEquals(version)) { tr("snapshot.changed") }
                    replace(previous, backup)
                }
                replace(next, file)
            }
            version = digest.digest()
        }
    }

    private fun copy(source: Path, target: Path): ByteArray = input(source).use { stream ->
        Files.newOutputStream(target, NOFOLLOW_LINKS).use(stream::transferTo)
        stream.messageDigest.digest()
    }

    private inline fun stage(target: Path, action: (Path) -> Unit) {
        Files.createDirectories(target.parent)
        val temp = Files.createTempFile(target.parent, "scene-", ".tmp")
        try {
            action(temp)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun replace(source: Path, target: Path) {
        require(Files.notExists(target, NOFOLLOW_LINKS) || Files.isRegularFile(target, NOFOLLOW_LINKS))
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        val defaultJson = Json {
            encodeDefaults = true
            prettyPrint = true
            ignoreUnknownKeys = true
        }
        val writer = Executor { Thread.ofVirtual().name("rendermesh-preview-save").start(it) }
    }
}
