package com.quietleaf.android.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import java.io.File
import java.security.MessageDigest

data class SecurityAuditSnapshot(
    val keystoreStatus: KeystoreStatus = KeystoreStatus.UNAVAILABLE,
    val isDebugBuild: Boolean = false,
    val isDebuggerAttached: Boolean = false,
    val signingCertShortSha256: String = "—",
    val rootIndicatorsFound: Boolean = false,
    val instrumentationIndicatorsFound: Boolean = false,
    val warnings: List<String> = emptyList()
)

/**
 * Informational, non-blocking runtime security self-check.
 * Never blocks normal users or triggers false-positive lockouts.
 */
object RuntimeIntegrity {
    private val rootPaths = arrayOf(
        "/system/app/Superuser.apk",
        "/sbin/su",
        "/system/bin/su",
        "/system/xbin/su",
        "/data/local/xbin/su",
        "/data/local/bin/su",
        "/data/adb/magisk"
    )

    fun inspect(
        context: Context,
        allowInsecureLocalHttp: Boolean
    ): SecurityAuditSnapshot {
        val keystoreStatus = SecureKeyStore.probeStatus()
        val isDebugBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val isDebuggerAttached = Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        val certSha = readSigningCertShortSha256(context)
        val rootFound = checkRootIndicators()
        val instrumentationFound = checkInstrumentationIndicators()

        val warnings = mutableListOf<String>()
        if (keystoreStatus == KeystoreStatus.CORRUPTED_OR_INVALIDATED) {
            warnings.add("AndroidKeyStore повреждён или сброшен — пересохраните API-ключ")
        } else if (keystoreStatus == KeystoreStatus.UNAVAILABLE) {
            warnings.add("AndroidKeyStore недоступен — сохранение новых ключей заблокировано")
        }
        if (isDebugBuild) {
            warnings.add("Установлена debug-сборка (в release включаются R8 Full Mode и isDebuggable=false)")
        }
        if (isDebuggerAttached) {
            warnings.add("Обнаружен подключённый отладчик")
        }
        if (rootFound) {
            warnings.add("Обнаружены признаки root-среды (проверка информационная)")
        }
        if (instrumentationFound) {
            warnings.add("Обнаружены признаки динамического анализа (информационно)")
        }
        if (allowInsecureLocalHttp) {
            warnings.add("Разрешён локальный незашифрованный HTTP (для Ollama/LAN)")
        }

        return SecurityAuditSnapshot(
            keystoreStatus = keystoreStatus,
            isDebugBuild = isDebugBuild,
            isDebuggerAttached = isDebuggerAttached,
            signingCertShortSha256 = certSha,
            rootIndicatorsFound = rootFound,
            instrumentationIndicatorsFound = instrumentationFound,
            warnings = warnings
        )
    }

    private fun readSigningCertShortSha256(context: Context): String {
        return runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                val sigs = info.signingInfo?.apkContentsSigners
                sigs?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return@runCatching "—"
            val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
            digest.take(8).joinToString(":") { "%02X".format(it) }
        }.getOrDefault("—")
    }

    private fun checkRootIndicators(): Boolean {
        val tags = Build.TAGS
        if (tags != null && tags.contains("test-keys", ignoreCase = true)) return true
        return rootPaths.any { path ->
            runCatching { File(path).exists() }.getOrDefault(false)
        }
    }

    private fun checkInstrumentationIndicators(): Boolean {
        val xposedPresent = runCatching {
            Class.forName("de.robv.android.xposed.XposedBridge")
            true
        }.getOrDefault(false)
        if (xposedPresent) return true

        return runCatching {
            val maps = File("/proc/self/maps")
            if (!maps.canRead()) return@runCatching false
            maps.useLines { lines ->
                lines.any { line ->
                    line.contains("frida-agent", ignoreCase = true) ||
                        line.contains("frida-gadget", ignoreCase = true)
                }
            }
        }.getOrDefault(false)
    }
}
