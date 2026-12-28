[English](README.md) | [Русский](README.ru.md)

# QuietLeaf Android (`v4.9.9`)

A lightweight native Android application built with **Kotlin + Jetpack Compose** for reading **web novels** with an isolated built-in browser, personal library, search, export, and on-the-fly translation powered by universal **LLM APIs** (OpenRouter, DeepSeek, Gemini, OpenAI, Claude, and custom OpenAI-compatible endpoints).

## Features
- **Isolated API Profiles:** Independent Base URL, encrypted API key (`AndroidKeyStore AES-256-GCM`), and model per provider — switch providers without losing settings or leaking credentials across endpoints. Includes dynamic `/models` discovery when testing an API connection.
- **Universal Chapter Navigation (`ChapterNavigationEngine`):** Resolves previous/next chapters and tables of contents across DOM links, `<select>` menus, JS/SPA buttons, and site adapters (including WebNovel).
- **Local Translation Cache (`ql_translations`):** Atomic on-disk caching of translated chapters scoped to the target language with configurable auto-pruning.
- **Reading Library:** Favorites, bookmarks, `All / Favorites / Bookmarks` filters, resume-from-last-position tracking, and item removal.
- **Structured Glossary (`GlossaryCodec`):** Categorized entries (**Character / Place / Term**) with quick add/remove UI and raw text editing mode.
- **Search & Inline Illustrations:** In-chapter search (original and translated text) with highlight navigation, live search across library and browser history in the drawer, and inline novel illustration loading.
- **Export (Android SAF):** Save chapters as **TXT (UTF-8)** or **EPUB 3.0** (`Translated / Original / Bilingual`) via Storage Access Framework with ZIP/EPUB validation.

## Security
Architectural security highlights (targeting **OWASP MASVS Level 2**) are documented in [SECURITY.md](SECURITY.md):
- `AndroidKeyStore` AES-256-GCM (`enc_v2:` with AAD) and safe migration from legacy storage.
- Disabled API redirects, strict `network_security_config.xml`, cleartext HTTP blocked by default outside opt-in local/LAN servers.
- Hardened `WebView` isolation, `HttpsSubresourceUpgrader`, `allowBackup="false"`, `data_extraction_rules.xml`, `taskAffinity=""`, `filterTouchesWhenObscured=true`, optional `FLAG_SECURE`, and R8 Full Mode.

## Roadmap

### Completed (`v4.9.x`)
- Focused **Novel-Only** architecture with clean module boundaries.
- Multi-provider API profiles with `AndroidKeyStore` encryption and dynamic `/models` fetching.
- Legacy `127.0.0.1:11434` custom URL upgrade migration and quick-clear UI.
- Adaptive universal chapter navigation engine (`ChapterNavigationEngine`) and site adapters.
- Streaming/resumable novel translation with partial-progress preservation and local caching.
- Structured glossary (`Character / Place / Term`), in-chapter search, inline illustrations, and TXT/EPUB 3.0 export.
- OWASP MASVS Level 2 hardening and JVM unit test suite.

### Short-Term (`v5.0`)
- Automated signed Release APK builds and GitHub Releases publishing via GitHub Actions.
- Multi-chapter **EPUB / TXT** book export.
- Background next-chapter preloading for smoother reading.
- Per-novel translation tone/prompt presets, plus in-place paragraph editing and re-translation.
- Glossary import/export (`JSON / CSV`) and per-title glossaries.

### Mid-Term (`v5.x`)
- Encrypted local backup & restore (library, reading progress, glossaries).
- Text-to-Speech (TTS) read-aloud mode.
- Custom typography / user font import (`.ttf` / `.otf`).
- Adaptive layouts for tablets and foldables.
- Expanded chapter-navigation compatibility across more novel platforms.

### Future / Exploratory
- Re-introducing manga/comic reading only as a decoupled optional module once a reliable on-device CV text-detection and clean rendering pipeline is available.

## Building & Releases
- **Prebuilt APKs:** Download compiled builds from [GitHub Releases](https://github.com/hummusmatzo-cell/QuietLeafAndroid/releases).
- **GitHub Actions CI:** Every push to `main` runs unit tests, Android Lint, and a debug APK build via [.github/workflows/security-and-test.yml](.github/workflows/security-and-test.yml).
- **Local Gradle Build:**
  1. Ensure JDK 17, Android SDK 35, and Gradle 8.10.2 are installed.
  2. Download the OFL fonts (`Newsreader` and `Inter`) into `app/src/main/res/font/` as shown in `.github/workflows/security-and-test.yml`.
  3. Run:
     ```bash
     gradle testDebugUnitTest lintDebug assembleDebug --no-daemon
     ```

## Contributing
Contributions, bug reports, and site-compatibility improvements are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).

## License
Released under the [MIT License](LICENSE).
