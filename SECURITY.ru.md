[English](SECURITY.md) | [Русский](SECURITY.ru.md)

# Политика безопасности — QuietLeaf Android (`v4.9.9`)

## Сообщение об уязвимостях
Если вы обнаружили уязвимость в QuietLeafAndroid, пожалуйста, не публикуйте детали и proof-of-concept в публичных issue. Опишите:
- версию приложения (`versionName` / `versionCode`) и версию Android;
- шаги воспроизведения;
- ожидаемое и фактическое поведение;
- возможное влияние (утечка ключа, обход ограничений WebView, OOM и т.д.).

## Архитектурные меры защиты (ориентир: OWASP MASVS Level 2)
| Домен MASVS | Реализованные меры |
|---|---|
| **MASVS-STORAGE** | API-ключ шифруется в `AndroidKeyStore` (`AES-256-GCM` + AAD `enc_v2:`, автомиграция старых `enc_v1:` и открытых ключей), отказ от сохранения открытого ключа при сбое Keystore, зануление временных байтовых массивов, `allowBackup="false"`, `data_extraction_rules.xml`, `backup_rules.xml`. |
| **MASVS-CRYPTO** | Используется только системный `AndroidKeyStore` / `javax.crypto` (`AES/GCM/NoPadding`, случайный IV на каждую операцию, 128-битный тег аутентификации). Собственных криптоалгоритмов нет. |
| **MASVS-NETWORK** | `network_security_config.xml` запрещает cleartext HTTP для всех внешних API-провайдеров (`openrouter.ai`, `api.deepseek.com`, `generativelanguage.googleapis.com`, `api.openai.com`, `api.anthropic.com`). В `LlmApiClient` отключены автоматические редиректы, установлен лимит ответа 2 МБ, rate-limit `250 ms`, `CacheControl.FORCE_NETWORK`, санитизация ошибок. Для локальных серверов (Ollama/LAN) требуется явное включение в настройках безопасности. |
| **MASVS-PLATFORM** | Единственная exported Activity (`MainActivity`) с `taskAffinity=""` (защита от Task Hijacking), `filterTouchesWhenObscured = true` (защита от tapjacking), опция `FLAG_SECURE` (защита от скриншотов). Нет `ContentProvider` / `Service` / `BroadcastReceiver`. |
| **MASVS-CODE** | Жёсткая изоляция `WebView` (`allowFileAccess=false`, `allowContentAccess=false`, `allowUniversalAccessFromFileURLs=false`, `saveFormData=false`, `databaseEnabled=false`, `setGeolocationEnabled(false)`, `setAcceptThirdPartyCookies(false)`, `safeBrowsingEnabled=true`, запрет `onReceivedSslError` bypass, отказ в `onPermissionRequest`, блокировка загрузок, блокировка небезопасных схем `file://`/`content://`/`javascript:`/`intent://`). В `HttpsSubresourceUpgrader`: 3 ручных редиректа без HTTPS→HTTP downgrade, Cookie scoping по хосту и лимит 20 МБ. |
| **MASVS-RESILIENCE** | Release: `isDebuggable = false`, `android.enableR8.fullMode=true`, `isMinifyEnabled = true`, `isShrinkResources = true`, `-repackageclasses 'ql'`, удаление `android.util.Log` и Kotlin Intrinsics. Информационный (неблокирующий) `RuntimeIntegrity`: статус Keystore, отпечаток сертификата подписи, признаки debug/root/Frida/Xposed. |

## Известные остаточные риски
1. **Certificate Pinning:** намеренно не включён для сторонних провайдеров API, так как провайдеры (OpenRouter, OpenAI, Anthropic, Google) регулярно ротируют сертификаты CDN/WAF; жёсткие pin в клиентском приложении без сервера обновлений приводят к отказу работы.
2. **Play Integrity API:** не интегрирован, так как приложение распространяется как самостоятельный APK вне Google Play без backend-сервера верификации.
3. **Кэш встроенных иллюстраций и переводов:** не шифруется пофайлово из-за нагрузки на мобильный CPU/память, однако хранится строго в приватном каталоге приложения (`cacheDir`/`filesDir`), исключён из бэкапа и очищается в один тап.
4. **Клиентская обфускация / root-проверки:** любые клиентские механизмы защиты от реверса можно обойти на контролируемом устройстве — они повышают стоимость анализа, но не заменяют серверную безопасность.
