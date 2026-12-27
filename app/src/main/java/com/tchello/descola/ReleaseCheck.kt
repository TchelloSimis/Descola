package com.tchello.descola

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.InputStreamReader
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private const val REPO = "https://github.com/TchelloSimis/Descola/releases"
internal const val RELEASE_LIMIT = 512 * 1024
internal const val RELEASE_TTL = 86_400L // segundos
private val stable = Regex("""(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}""")
private val validator = Regex("(?:W/)?\"[!#-~]{1,128}\"")
private fun canonical(value: String) = value.length <= 64 && stable.matches(value)

internal fun releasePage(version: String): String {
    require(canonical(version))
    return "$REPO/tag/v$version"
}

internal fun newerRelease(version: String, installed: String): Boolean {
    if (!canonical(version) || !canonical(installed)) return false
    val local = installed.split('.')
    version.split('.').forEachIndexed { i, part ->
        if (part != local[i]) return compareValuesBy(part, local[i], { it.length }, { it }) > 0
    }
    return false
}

private fun JsonReader.text(): String {
    require(peek() == JsonToken.STRING)
    return nextString()
}

private inline fun JsonReader.fields(read: (String) -> Unit) {
    val seen = mutableSetOf<String>()
    beginObject()
    while (hasNext()) {
        val key = nextName()
        require(seen.add(key))
        read(key)
    }
    endObject()
}

// A URL do arquivo serve apenas para conferir a origem. Nunca é aberta.
private fun JsonReader.uploads(): List<String> = buildList {
    beginArray()
    while (hasNext()) {
        var name = ""
        var url = ""
        var uploaded = false
        var size = 0L
        fields { key ->
            when (key) {
                "name" -> name = text()
                "state" -> uploaded = text() == "uploaded"
                "browser_download_url" -> url = text()
                "size" -> {
                    require(peek() == JsonToken.NUMBER)
                    size = nextString().toLong()
                }
                else -> skipValue()
            }
        }
        if (uploaded && size > 0 && name.startsWith("Descola-") && name.endsWith(".apk")) {
            val version = name.removePrefix("Descola-").removeSuffix(".apk")
            if (canonical(version) && url == "$REPO/download/v$version/$name") add(version)
        }
    }
    endArray()
}

internal fun parseRelease(body: ByteArray): String? {
    if (body.size > RELEASE_LIMIT) return null
    return try {
        JsonReader(InputStreamReader(body.inputStream(), Charsets.UTF_8.newDecoder())).use { json ->
            json.strictness = Strictness.STRICT
            var page = ""
            var tag = ""
            var published = false
            var draft = true
            var preview = true
            var packages = emptyList<String>()
            json.fields { key ->
                when (key) {
                    "tag_name" -> tag = json.text()
                    "html_url" -> page = json.text()
                    "published_at" -> published = Instant.parse(json.text()).isAfter(Instant.EPOCH)
                    "draft" -> draft = json.nextBoolean()
                    "prerelease" -> preview = json.nextBoolean()
                    "assets" -> packages = json.uploads()
                    else -> json.skipValue()
                }
            }
            require(json.peek() == JsonToken.END_DOCUMENT)
            val version = tag.removePrefix("v")
            version.takeIf {
                published && !draft && !preview && tag.startsWith('v') && canonical(it) &&
                    page == releasePage(it) && packages.count { apk -> apk == it } == 1
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

internal data class ReleaseCache(val version: String, val etag: String?, val at: Long) {
    fun valid(now: Long) = at > 0 && now >= at && now - at < RELEASE_TTL && canonical(version)
    fun condition(now: Long) = etag?.takeIf { valid(now) && validator.matches(it) }
}

internal data class ReleaseResult(
    val confirmed: ReleaseCache? = null,
    val error: String? = null,
    val waitSeconds: Long = 0
)

private fun retrySeconds(header: String?, now: Long): Long {
    if (header == null) return 0
    header.toLongOrNull()?.let { return it.coerceAtLeast(0) }
    return try {
        ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - now
    } catch (_: java.time.DateTimeException) { 0 }
}

// reset é o instante Unix informado pelo GitHub quando a cota se esgota.
internal fun releaseResponse(
    code: Int, now: Long, body: ByteArray? = null, cache: ReleaseCache? = null,
    etag: String? = null, retryAfter: String? = null, reset: Long? = null
): ReleaseResult {
    val limited = code == 429 || code == 403
    val wait = maxOf(if (limited || reset != null) 60L else 0L, retrySeconds(retryAfter, now),
        (reset?.coerceAtLeast(0) ?: 0L) - now).coerceAtMost(RELEASE_TTL)
    val token = etag?.takeIf { validator.matches(it) }
    val confirmed = when (code) {
        200 -> body?.let(::parseRelease)?.let { ReleaseCache(it, token, now) }
        304 -> cache?.takeIf {
            val sent = it.condition(now)
            sent != null && (etag == null || token?.removePrefix("W/") == sent.removePrefix("W/"))
        }?.copy(at = now)
        else -> null
    }
    if (confirmed != null) return ReleaseResult(confirmed, waitSeconds = wait)
    val error = when {
        limited -> "O GitHub limitou as consultas."
        code == 404 -> "Nenhuma versão publicada no GitHub."
        code == 200 || code == 304 -> "Não foi possível confirmar a versão publicada."
        else -> "Falha na consulta ao GitHub (HTTP $code)."
    }
    return ReleaseResult(error = error, waitSeconds = wait)
}
