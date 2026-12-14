# ARTRED Android 0.1.0

Android 7.0+ (API 24), target SDK 36. Java 17 language level, local WebView assets, jsoup 1.24.1. The dependency and its license are in app/libs. Adapted from the authorized Catalog Live baseline bd46ebdcbcff93b60820986e011f99f6664e3679.

## Local build

Use PowerShell 7 with ANDROID_HOME pointing at an Android SDK with platform 36 and build-tools 36.0.0. Set JAVA_HOME to a compatible JDK (tested with Android Studio JBR). From the project root run

```powershell
.\build-demo.ps1
adb install -r build/local/ARTRED-v0.1.0.apk
```

The first local build creates a unique key and random password under signing/. Protect and back up this directory separately. It is excluded from source control. An independent checkout generates a different certificate unless the original signing directory is restored. Only the original key can sign updates to an existing installation.

## Offline regression suite

Use a dedicated emulator with Android 13+ and Python 3. Set ANDROID_SERIAL to the target emulator. Run

```powershell
.\build-demo.ps1 -Fixture
adb install -r build/local/ARTRED-Catalog-Fixtures.apk
python fixtures/verify-fixtures.py
```

This resets the notification baseline of the separate fixture app and grants it notification permission. It uses synthetic HTML without Internet permission. Tap the resulting notification to open the combined daily list.

## Website and cache

The app reads public HTTPS pages. It does not run external scripts or contain a product database. The first successful refresh establishes the notification baseline. The site can return an HTML verification challenge with HTTP 200. On a new installation the catalog requires a successful website response. Later failures leave cached data available. Use Retry when the website is available.

Product and article data are stored in private files. Media is cached separately and may be reclaimed by Android. Sheet previews are sampled and the full-screen viewer decodes visible regions. PDF links require a model match and successful Android PDF validation. Notifications use a persisted daily network job and an immediate foreground check.
