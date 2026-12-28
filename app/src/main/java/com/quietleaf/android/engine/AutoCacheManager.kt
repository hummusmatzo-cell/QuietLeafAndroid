package com.quietleaf.android.engine

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class CacheCleanupReport(
    val removedFiles: Int,
    val freedBytes: Long,
    val remainingBytes: Long,
    val complete: Boolean = remainingBytes == 0L
)

internal fun clearCacheFiles(dirs: List<File>, recursiveDirs: Set<File> = emptySet()): CacheCleanupReport {
    var removed = 0
    var freed = 0L
    var remaining = 0L
    var complete = true
    for (dir in dirs) {
        try {
            if (!dir.exists()) continue
            if (dir in recursiveDirs) {
                if (!dir.deleteRecursively()) {
                    complete = false
                    remaining += dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                }
                continue
            }
            val files = dir.listFiles()
            if (files == null) {
                complete = false
                continue
            }
            for (file in files) {
                if (!file.isFile) continue
                val size = file.length()
                if (file.delete()) {
                    removed++
                    freed += size
                }
            }
            val leftovers = dir.listFiles()
            if (leftovers == null || leftovers.isNotEmpty()) complete = false
            remaining += leftovers.orEmpty().filter { it.isFile }.sumOf { it.length() }
        } catch (_: SecurityException) {
            complete = false
        }
    }
    return CacheCleanupReport(removed, freed, remaining, complete)
}

/**
 * Concurrency-safe cache & privacy manager covering:
 * - `filesDir/ql_translations` (measured & clearable cached novel translations)
 * - Automatic cleanup of legacy directories from earlier versions with manga/vision support
 * - Full browser cookies/WebStorage wipe
 */
object AutoCacheManager {
    private const val TRANSLATIONS_DIR = "ql_translations"
    private const val LEGACY_ORIG_PANELS_DIR = "ql_orig_panels"
    private const val LEGACY_CLEAN_DIR = "ql_cleaned_panels"
    private const val LEGACY_VISION_CACHE_DIR = "ql_vision_cache"
    private const val LEGACY_VISION_USER_EDITS_DIR = "ql_vision_user_edits"

    private val ioMutex = Mutex()

    private fun translationsDir(context: Context): File = File(context.filesDir, TRANSLATIONS_DIR)
    private fun legacyDirs(context: Context): List<File> = listOf(
        File(context.cacheDir, LEGACY_ORIG_PANELS_DIR),
        File(context.cacheDir, LEGACY_CLEAN_DIR),
        File(context.filesDir, LEGACY_VISION_CACHE_DIR),
        File(context.filesDir, LEGACY_VISION_USER_EDITS_DIR)
    )

    suspend fun autoPrune(
        context: Context,
        maxQuotaMb: Int = 120
    ): CacheCleanupReport = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            var removed = 0
            var freed = 0L
            val now = System.currentTimeMillis()

            // Reclaim any legacy manga/vision cache directories left over from earlier versions
            for (legacy in legacyDirs(context)) {
                if (!legacy.exists()) continue
                legacy.walkTopDown().filter { it.isFile }.forEach { f ->
                    val len = f.length()
                    if (f.delete()) {
                        removed++
                        freed += len
                    }
                }
                legacy.deleteRecursively()
            }

            // Clean stale temp files and enforce LRU disk quota only if translations exceed maxQuotaMb
            val translationFiles = translationsDir(context).listFiles().orEmpty().filter { it.isFile }
            val activeTranslations = mutableListOf<File>()
            for (f in translationFiles) {
                if (f.name.contains(".tmp") && now - f.lastModified() > 60_000L) {
                    val len = f.length()
                    if (f.delete()) {
                        removed++
                        freed += len
                    }
                } else {
                    activeTranslations.add(f)
                }
            }

            val maxBytes = maxQuotaMb.coerceAtLeast(30).toLong() * 1024L * 1024L
            activeTranslations.sortBy { it.lastModified() }
            var translationBytes = activeTranslations.sumOf { it.length() }
            var idx = 0
            while (translationBytes > maxBytes && idx < activeTranslations.size) {
                val f = activeTranslations[idx++]
                val len = f.length()
                if (f.delete()) {
                    removed++
                    freed += len
                    translationBytes -= len
                }
            }

            CacheCleanupReport(
                removedFiles = removed,
                freedBytes = freed,
                remainingBytes = translationBytes.coerceAtLeast(0L)
            )
        }
    }

    suspend fun clearAll(context: Context): CacheCleanupReport = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val legacy = legacyDirs(context)
            clearCacheFiles(
                dirs = listOf(translationsDir(context)) + legacy,
                recursiveDirs = legacy.toSet()
            )
        }
    }

    suspend fun wipeBrowserData(context: Context): CacheCleanupReport {
        val browserCleared = withContext(Dispatchers.Main) {
            val cookiesCleared = try {
                val manager = CookieManager.getInstance()
                suspendCancellableCoroutine<Unit> { continuation ->
                    manager.removeAllCookies { continuation.resume(Unit) }
                }
                manager.flush()
                !manager.hasCookies()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            val storageCleared = runCatching { WebStorage.getInstance().deleteAllData() }.isSuccess
            cookiesCleared && storageCleared
        }
        val report = clearAll(context)
        return report.copy(complete = report.complete && browserCleared)
    }
}
