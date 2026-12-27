package io.github.micheanl.rendermesh.tools.launcher

import com.google.gson.JsonParser
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.Executors

private const val ASSET_HOST = "https://resources.download.minecraft.net"
private const val DOWNLOAD_THREADS = 16

private fun download(http: HttpClient, file: File) {
    val url = URI("$ASSET_HOST/${file.parentFile.name}/${file.name}")
    val request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(2)).build()
    val response = http.send(request, HttpResponse.BodyHandlers.ofByteArray())
    check(response.statusCode() == 200) { "HTTP ${response.statusCode()} for $url" }
    val digest = MessageDigest.getInstance("SHA-1").digest(response.body())
    check(HexFormat.of().formatHex(digest) == file.name) { "Invalid asset: $url" }
    file.parentFile.mkdirs()
    file.writeBytes(response.body())
}

internal fun prepareAssets(index: File, assets: File) {
    val objects = index.reader().use { JsonParser.parseReader(it).asJsonObject.getAsJsonObject("objects") }
    val missing = objects.entrySet().mapNotNull { (_, value) ->
        val hash = value.asJsonObject["hash"].asString
        val file = assets.resolve("objects/${hash.take(2)}/$hash")
        file.takeUnless { it.length() == value.asJsonObject["size"].asLong }
    }.distinct()

    if (missing.isNotEmpty()) {
        println("Downloading ${missing.size} Minecraft assets")
        HttpClient.newHttpClient().use { http ->
            Executors.newFixedThreadPool(DOWNLOAD_THREADS).use { pool ->
                missing.map { pool.submit { download(http, it) } }.forEach { it.get() }
            }
        }
    }
    index.copyTo(assets.resolve("indexes/${index.name}"), overwrite = true)
}
