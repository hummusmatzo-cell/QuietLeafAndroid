[English](CONTRIBUTING.md) | [Русский](CONTRIBUTING.ru.md)

# Contributing to QuietLeaf Android

Thank you for your interest in contributing to **QuietLeaf Android**! This guide covers how to report bugs, propose features, set up the project locally, and submit pull requests.

## Ways to Contribute
- **Bug Reports:** Open an issue with the app version (`versionName` / `versionCode`), Android version, affected website (if relevant), clear reproduction steps, and expected vs. actual behavior.
- **Feature Requests:** Check the [Roadmap in README.md](README.md#roadmap) first to avoid duplicates, then describe the use case and desired behavior.
- **Site Compatibility & Navigation:** Improvements to `ChapterNavigationEngine`, parsers, and site adapters are very welcome — include real HTML/URL test cases without fabricating unsupported links.
- **Pull Requests:** Bug fixes, unit tests, documentation improvements, and focused features aligned with the Novel-Only architecture.

## Development Setup & Verification
1. Install **JDK 17**, **Android SDK 35**, and **Gradle 8.10.2**.
2. Download the OFL fonts (`Newsreader` and `Inter`) into `app/src/main/res/font/` as configured in [.github/workflows/security-and-test.yml](.github/workflows/security-and-test.yml).
3. Run unit tests, Android Lint, and a debug build:
   ```bash
   gradle testDebugUnitTest lintDebug assembleDebug --no-daemon
   ```

## Code & Architecture Conventions
- Written in **Kotlin + Jetpack Compose**; keep module boundaries clean:
  - `model/` — data models, API profiles, glossary codec
  - `data/` — DataStore persistence and migrations
  - `engine/` — LLM API client, chapter navigation, extraction, caching, export
  - `security/` — `AndroidKeyStore`, URL/input guards, runtime integrity checks
  - `ui/` — Compose screens, ViewModel, theme, and reusable components
- Add or update JVM unit tests in `app/src/test/java/com/quietleaf/android/` for every behavioral change or bug fix.
- **Never commit** API keys, tokens, keystores (`.jks`/`.keystore`), `.env` files, compiled `.apk`/`.aab` files, downloaded `.ttf` fonts, or the generated `colab_patch.py`.

## Security Requirements
All contributions must respect [SECURITY.md](SECURITY.md) (targeting **OWASP MASVS Level 2**):
- Do **not** store API keys or secrets in plaintext or log them in exceptions/crash messages.
- Do **not** disable SSL/TLS verification, Safe Browsing, or WebView isolation flags.
- Do **not** re-enable automatic redirects on LLM API requests.
- Do **not** add code intended to bypass CAPTCHAs, Cloudflare, or other anti-bot/WAF protections.

## Pull Request Checklist
- Work on a focused branch off `main` with a clear commit message.
- Keep diffs minimal and avoid unrelated refactoring.
- Ensure the **Android Security & Tests** GitHub Actions workflow passes.
- Clearly state in your PR description what was tested via unit tests vs. on a real Android device/emulator.

## License
By submitting a contribution, you agree that it will be licensed under the [MIT License](LICENSE).
