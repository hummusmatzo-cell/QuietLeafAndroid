package com.quietleaf.android.engine

import com.quietleaf.android.security.SecurityGuard
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Upgrades mixed/cleartext HTTP GET subresource requests from WebView to HTTPS
 * using OkHttp without sending X-Requested-With, preserving safe headers and
 * enforcing redirect/size/downgrade protections.
 */
object HttpsSubresourceUpgrader {
    data class UpgradedSubresource(
        val mimeType: String,
        val charset: String?,
        val statusCode: Int,
        val reasonPhrase: String,
        val headers: Map<String, String>,
        val bytes: ByteArray
    )

    private const val MAX_DOWNLOAD_BYTES = 20 * 1024 * 1024
    private const val MAX_REDIRECTS = 3

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 8
        })
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private fun resolveHostCookie(url: String): String =
        runCatching { android.webkit.CookieManager.getInstance()?.getCookie(url) }
            .getOrNull()
            .orEmpty()
            .trim()

    fun fetchHttpsUpgradedSubresource(
        httpsUrl: String,
        requestHeaders: Map<String, String>
    ): UpgradedSubresource? {
        if (!httpsUrl.startsWith("https://", ignoreCase = true) || !SecurityGuard.isSafeWebUrl(httpsUrl)) {
            return null
        }
        val safeHeaderNames = setOf("accept", "referer", "user-agent", "accept-language")
        var currentUrl = httpsUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!SecurityGuard.isSafeWebUrl(currentUrl)) return null
            val currentScheme = SecurityGuard.extractScheme(currentUrl)
            val reqBuilder = Request.Builder().url(currentUrl)
            for ((k, v) in requestHeaders) {
                if (k.lowercase() in safeHeaderNames && v.isNotBlank()) {
                    reqBuilder.header(k, v)
                }
            }
            val hostCookie = resolveHostCookie(currentUrl)
            if (hostCookie.isNotBlank()) {
                reqBuilder.header("Cookie", hostCookie)
            }

            val step = runCatching<Pair<UpgradedSubresource?, String?>> {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location") ?: return@use Pair<UpgradedSubresource?, String?>(null, null)
                        val resolved = runCatching { URI(currentUrl).resolve(loc).toString() }.getOrNull()
                            ?: return@use Pair<UpgradedSubresource?, String?>(null, null)
                        val nextScheme = SecurityGuard.extractScheme(resolved)
                        if (currentScheme == "https" && nextScheme == "http") {
                            return@use Pair<UpgradedSubresource?, String?>(null, null)
                        }
                        return@use Pair<UpgradedSubresource?, String?>(null, resolved)
                    }
                    val body = resp.body ?: return@use Pair<UpgradedSubresource?, String?>(null, null)
                    if (body.contentLength() > MAX_DOWNLOAD_BYTES) {
                        return@use Pair<UpgradedSubresource?, String?>(null, null)
                    }
                    val data: ByteArray? = body.byteStream().use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_DOWNLOAD_BYTES) return@use null
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    }
                    if (data == null) return@use Pair<UpgradedSubresource?, String?>(null, null)
                    val rawContentType = resp.header("Content-Type").orEmpty()
                    val mimeType = rawContentType.substringBefore(';').trim().ifBlank { "application/octet-stream" }
                    val charset = rawContentType.split(';')
                        .drop(1)
                        .firstOrNull { it.trim().startsWith("charset=", ignoreCase = true) }
                        ?.substringAfter('=')
                        ?.trim()
                        ?.removeSurrounding("\"")
                        ?.takeIf { it.isNotBlank() }
                    val safeRespHeaders = mutableMapOf<String, String>()
                    for (hName in listOf(
                        "Cache-Control",
                        "Access-Control-Allow-Origin",
                        "Access-Control-Allow-Credentials",
                        "Vary"
                    )) {
                        resp.header(hName)?.let { safeRespHeaders[hName] = it }
                    }
                    val reason = resp.message.ifBlank { if (resp.isSuccessful) "OK" else "Error" }
                    Pair(
                        UpgradedSubresource(
                            mimeType = mimeType,
                            charset = charset,
                            statusCode = resp.code.coerceIn(100, 599),
                            reasonPhrase = reason,
                            headers = safeRespHeaders,
                            bytes = data
                        ),
                        null
                    )
                }
            }.getOrNull() ?: return null

            val (resource, nextUrl) = step
            if (resource != null) return resource
            if (nextUrl != null && hop < MAX_REDIRECTS) {
                currentUrl = nextUrl
                continue
            }
            return null
        }
        return null
    }
}
