package com.tchello.descola

import android.content.Context
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.net.CookieHandler
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume

internal data class UpdateState(
    val automatic: Boolean = true,
    val checking: Boolean = false,
    val available: String? = null,
    val message: String? = null
)

private const val LATEST = "https://api.github.com/repos/TchelloSimis/Descola/releases/latest"
private const val TIMEOUT = "O GitHub demorou para responder. Tente novamente."
private fun nowSeconds() = System.currentTimeMillis() / 1000L

// Chamadas e estado na thread principal do ViewModel; apenas o transporte faz E/S de rede.
internal class AppUpdates(
    private val prefs: android.content.SharedPreferences,
    private val scope: CoroutineScope,
    private val fetch: suspend (ReleaseCache?) -> ReleaseResult
) {
    private var cache = ReleaseCache(
        prefs.getString("version", null).orEmpty(), prefs.getString("etag", null), prefs.getLong("at", 0)
    ).takeIf { it.valid(nowSeconds()) }
    private var request: Job? = null
    private var manualRequest = false
    private var expiry: Job? = null
    private var current by mutableStateOf(UpdateState(
        automatic = prefs.getBoolean("automatic", true), available = available()
    ))
    val state: UpdateState get() = current

    init { refresh() }

    // Revalidate after deep sleep as well as on the timer. This never contacts GitHub.
    fun refresh() {
        val now = nowSeconds()
        if (cache?.valid(now) == false) {
            cache = null
            current = current.copy(available = null, message = current.message.takeUnless { it == UP_TO_DATE })
        }
        scheduleExpiry()
        if (!current.checking) current = current.copy(message = rateMessage(now) ?: prefs.getString("error", null)
            ?: UP_TO_DATE.takeIf { cache != null && available() == null })
    }

    private fun rateMessage(now: Long): String? {
        val remaining = prefs.getLong("until", 0) - now
        if (remaining !in 1L..RELEASE_TTL) return null
        val reason = prefs.getString("error", null) ?: "O GitHub limitou as consultas."
        val wait = if (remaining < 60) "$remaining s" else "${(remaining + 59) / 60} min"
        return "$reason Tente em $wait."
    }

    private fun available() = cache?.takeIf { it.valid(nowSeconds()) }?.version
        ?.takeIf { newerRelease(it, BuildConfig.VERSION_NAME) }

    private fun scheduleExpiry() {
        expiry?.cancel()
        val saved = cache ?: return
        expiry = scope.launch {
            delay((saved.at + RELEASE_TTL - nowSeconds()).coerceAtLeast(0) * 1000L)
            refresh()
        }
    }

    fun setAutomatic(enabled: Boolean) {
        if (current.automatic == enabled) return
        prefs.edit { putBoolean("automatic", enabled) }
        current = current.copy(automatic = enabled)
        if (enabled) check() else if (!manualRequest) {
            request?.cancel()
            request = null
            current = current.copy(checking = false)
        }
    }

    fun check(manual: Boolean = false) {
        if (!scope.isActive) return
        refresh()
        if (!manual && !current.automatic) return
        if (current.checking) {
            if (manual) manualRequest = true
            return
        }
        val now = nowSeconds()
        if (rateMessage(now) != null) return
        val saved = cache?.takeIf { it.valid(now) }
        manualRequest = manual
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            request = coroutineContext[Job]
            current = current.copy(checking = true, message = null)
            try {
                val result = try {
                    withTimeoutOrNull(15_000L) { fetch(saved) } ?: ReleaseResult(error = TIMEOUT)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: SocketTimeoutException) {
                    ReleaseResult(error = TIMEOUT)
                } catch (_: Exception) {
                    ReleaseResult(error = "Não foi possível acessar o GitHub. Confira a conexão.")
                }
                ensureActive()
                finish(result)
            } finally {
                if (request === coroutineContext[Job]) {
                    request = null
                    current = current.copy(checking = false)
                }
            }
        }
    }

    private fun finish(result: ReleaseResult) {
        val confirmed = result.confirmed
        val failures = if (confirmed == null) (prefs.getInt("failures", 0) + 1).coerceIn(1, 7) else 0
        val backoff = if (failures == 0) 0L else 5L shl (failures - 1)
        prefs.edit {
            if (confirmed != null) {
                cache = confirmed
                putLong("at", confirmed.at).putString("version", confirmed.version).putString("etag", confirmed.etag)
                scheduleExpiry()
            }
            putInt("failures", failures).putString("error", result.error)
            putLong("until", nowSeconds() + maxOf(backoff, result.waitSeconds))
        }
        val latest = available()
        current = current.copy(available = latest, message = result.error ?: UP_TO_DATE.takeIf { latest == null })
    }

    companion object {
        // Share the flight and opt-out across activities, including external share targets.
        private var shared: AppUpdates? = null
        @Synchronized fun forApp(context: Context): AppUpdates = shared ?: AppUpdates(
            context.applicationContext.getSharedPreferences("app-updates", Context.MODE_PRIVATE),
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), ::fetchRelease
        ).also { shared = it }

        private const val UP_TO_DATE = "O Descola está atualizado."
    }
}

// O cancelamento não deve esperar DNS ou leitura bloqueante, nem fechar o socket na UI.
private suspend fun fetchRelease(cache: ReleaseCache?): ReleaseResult = suspendCancellableCoroutine { reply ->
    val io = Dispatchers.IO.asExecutor()
    val active = AtomicReference<HttpsURLConnection>()
    reply.invokeOnCancellation {
        active.getAndSet(null)?.let { connection -> io.execute { runCatching { connection.disconnect() } } }
    }
    io.execute {
        if (!reply.isActive) return@execute
        val result = try {
            check(CookieHandler.getDefault() == null)
            val connection = URL(LATEST).openConnection() as HttpsURLConnection
            active.set(connection)
            try {
                if (!reply.isActive) return@execute
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 6_000
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", "Descola")
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                val sent = cache?.takeIf { it.condition(nowSeconds()) != null }
                if (sent != null) connection.setRequestProperty("If-None-Match", sent.etag)
                val code = connection.responseCode
                check(connection.url.toExternalForm() == LATEST)
                val reset = if (code == 403 || code == 429 || connection.getHeaderField("X-RateLimit-Remaining") == "0") {
                    connection.getHeaderField("X-RateLimit-Reset")?.toLongOrNull() ?: 0L
                } else null
                val body = if (code == 200 && connection.contentLengthLong <= RELEASE_LIMIT) {
                    connection.inputStream.use { input ->
                        val bytes = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (reply.isActive) {
                            val n = input.read(buf, 0, minOf(buf.size, RELEASE_LIMIT + 1 - bytes.size()))
                            if (n < 0) return@use bytes.toByteArray()
                            if (bytes.size() + n > RELEASE_LIMIT) break
                            bytes.write(buf, 0, n)
                        }
                        null
                    }
                } else null
                releaseResponse(code, nowSeconds(), body, sent, connection.getHeaderField("ETag"),
                    connection.getHeaderField("Retry-After"), reset)
            } finally {
                active.getAndSet(null)?.disconnect()
            }
        } catch (error: Exception) {
            reply.resumeWith(Result.failure(error))
            return@execute
        }
        if (reply.isActive) reply.resume(result)
    }
}