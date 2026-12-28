package com.quietleaf.android.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.quietleaf.android.security.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Hardened inline illustration loader for Novel Reader.
 * Upgrades HTTP to HTTPS when possible, validates image magic bytes, blocks
 * protocol downgrades and oversized payloads, and downsamples bitmaps to protect memory.
 */
object NovelImageLoader {
    private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
    private const val MAX_REDIRECTS = 3
    private const val MAX_DECODE_WIDTH_PX = 1600
    private const val CACHE_MAX_BYTES = 16 * 1024 * 1024

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(6, 2, TimeUnit.MINUTES))
        .dispatcher(Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        })
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val memoryCache = object : LruCache<String, Bitmap>(CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun clearMemoryCache() {
        memoryCache.evictAll()
    }

    suspend fun loadBitmap(
        rawUrl: String,
        referer: String = "",
        context: android.content.Context? = null
    ): Bitmap? = withContext(Dispatchers.IO) {
        val cleanRaw = rawUrl.trim()
        if (!SecurityGuard.isSafeWebUrl(cleanRaw) || PageContentClassifier.isBlockedExternalAppUrl(cleanRaw)) {
            return@withContext null
        }
        val targetUrl = BrowserSessionController.upgradeHttpToHttpsIfRemote(cleanRaw) ?: cleanRaw
        memoryCache.get(targetUrl)?.takeIf { !it.isRecycled }?.let { return@withContext it }

        val ua = runCatching {
            context?.let { WebSettings.getDefaultUserAgent(it) }
        }.getOrNull().orEmpty()

        val bytes = downloadImageBytes(targetUrl, referer, ua) ?: return@withContext null
        if (!SecurityGuard.isValidImageMagic(bytes)) return@withContext null
        val bitmap = decodeSampledBitmap(bytes, MAX_DECODE_WIDTH_PX) ?: return@withContext null
        memoryCache.put(targetUrl, bitmap)
        bitmap
    }

    private fun downloadImageBytes(startUrl: String, referer: String, userAgent: String): ByteArray? {
        var currentUrl = startUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!SecurityGuard.isSafeWebUrl(currentUrl)) return null
            val currentScheme = SecurityGuard.extractScheme(currentUrl)
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .header("Accept", "image/avif,image/webp,image/png,image/jpeg,*/*;q=0.8")
            if (referer.isNotBlank() && SecurityGuard.isSafeWebUrl(referer)) {
                reqBuilder.header("Referer", referer)
            }
            if (userAgent.isNotBlank()) {
                reqBuilder.header("User-Agent", userAgent)
            }
            val cookie = runCatching { CookieManager.getInstance()?.getCookie(currentUrl) }
                .getOrNull()
                .orEmpty()
                .trim()
            if (cookie.isNotBlank()) {
                reqBuilder.header("Cookie", cookie)
            }

            val step = runCatching<Pair<ByteArray?, String?>> {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location") ?: return@use Pair(null, null)
                        val resolved = runCatching { URI(currentUrl).resolve(loc).toString() }.getOrNull()
                            ?: return@use Pair(null, null)
                        val nextScheme = SecurityGuard.extractScheme(resolved)
                        if (currentScheme == "https" && nextScheme == "http") {
                            return@use Pair(null, null)
                        }
                        return@use Pair(null, resolved)
                    }
                    if (!resp.isSuccessful) return@use Pair(null, null)
                    val body = resp.body ?: return@use Pair(null, null)
                    if (body.contentLength() > MAX_IMAGE_BYTES) return@use Pair(null, null)
                    val data = body.byteStream().use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_IMAGE_BYTES) return@use null
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    }
                    Pair(data, null)
                }
            }.getOrNull() ?: return null

            val (bytes, nextUrl) = step
            if (bytes != null) return bytes
            if (nextUrl != null && hop < MAX_REDIRECTS) {
                currentUrl = nextUrl
                continue
            }
            return null
        }
        return null
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxWidthPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxWidthPx * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }.getOrNull()
    }
}
