[English](SECURITY.md) | [Русский](SECURITY.ru.md)

# Security Policy — QuietLeaf Android (`v4.9.9`)

## Reporting a Vulnerability
If you discover a security vulnerability in QuietLeafAndroid, please do **not** publish details or proof-of-concept exploits in public issues. Include:
- app version (`versionName` / `versionCode`) and Android version;
- steps to reproduce;
- expected vs. actual behavior;
- potential impact (e.g., API key leak, WebView restriction bypass, OOM).

## Architectural Security Controls (Target: OWASP MASVS Level 2)
| MASVS Domain | Implemented Controls |
|---|---|
| **MASVS-STORAGE** | API keys are encrypted via `AndroidKeyStore` (`AES-256-GCM` + AAD `enc_v2:`, automatic migration from legacy `enc_v1:` and plaintext keys). Refuses to persist plaintext keys on Keystore failure, zeroes temporary byte arrays, sets `allowBackup="false"`, and includes `data_extraction_rules.xml` and `backup_rules.xml`. |
| **MASVS-CRYPTO** | Uses only platform `AndroidKeyStore` / `javax.crypto` (`AES/GCM/NoPadding`, random IV per encryption, 128-bit authentication tag). No custom cryptographic algorithms. |
| **MASVS-NETWORK** | `network_security_config.xml` disables cleartext HTTP for all built-in external API providers (`openrouter.ai`, `api.deepseek.com`, `generativelanguage.googleapis.com`, `api.openai.com`, `api.anthropic.com`). `LlmApiClient` disables automatic redirects, enforces a 2 MB response cap, rate-limits requests (`250 ms`), uses `CacheControl.FORCE_NETWORK`, and sanitizes errors. Local/LAN servers (e.g. Ollama) require explicit opt-in in Security settings. |
| **MASVS-PLATFORM** | Single exported Activity (`MainActivity`) with `taskAffinity=""` (task hijacking mitigation), `filterTouchesWhenObscured = true` (tapjacking mitigation), and optional `FLAG_SECURE` (screenshot blocking). No exported `ContentProvider`, `Service`, or `BroadcastReceiver`. |
| **MASVS-CODE** | Strict `WebView` isolation (`allowFileAccess=false`, `allowContentAccess=false`, `allowUniversalAccessFromFileURLs=false`, `saveFormData=false`, `databaseEnabled=false`, `setGeolocationEnabled(false)`, `setAcceptThirdPartyCookies(false)`, `safeBrowsingEnabled=true`, SSL error bypass disabled, permission requests denied, downloads blocked, unsafe schemes `file://`/`content://`/`javascript:`/`intent://` blocked). `HttpsSubresourceUpgrader` allows at most 3 manual redirects without HTTPS→HTTP downgrade, host-scoped cookies, and a 20 MB cap. |
| **MASVS-RESILIENCE** | Release builds enable `isDebuggable = false`, `android.enableR8.fullMode=true`, `isMinifyEnabled = true`, `isShrinkResources = true`, `-repackageclasses 'ql'`, and strip `android.util.Log` and Kotlin Intrinsics. Informational (non-blocking) `RuntimeIntegrity` reports Keystore status, signing certificate fingerprint, and debug/root/Frida/Xposed indicators. |

## Known Residual Risks
1. **Certificate Pinning:** Intentionally omitted for third-party LLM API providers because providers (OpenRouter, OpenAI, Anthropic, Google) regularly rotate CDN/WAF certificates; hardcoded pins without a managed update server break app connectivity.
2. **Play Integrity API:** Not integrated because the app is distributed as a standalone APK outside Google Play without a verification backend.
3. **Inline Illustration & Translation Cache:** Not encrypted file-by-file to avoid mobile CPU/memory overhead, but stored strictly inside private app storage (`cacheDir`/`filesDir`), excluded from backups, and clearable in one tap.
4. **Client-Side Obfuscation & Root Checks:** Any client-side anti-reverse control can be bypassed on a compromised device — these raise analysis cost but do not replace server-side security.
