# מסנן ידידים

Kotlin Android app for Android 10+. Setup and validation: [הוראות התקנה](INSTALL-he.md).

## Build and test

Use JDK 17, Android SDK platform 35, build-tools 35.0.0, and the pinned Gradle wrapper.

```sh
./gradlew testDebugUnitTest lintRelease
./gradlew assembleDebug
```

The Android release workflow runs the plain JVM parser, geometry and fail-open tests and Android lint before signing. A separate Android integration tests workflow runs the full Robolectric suite without signing secrets; check both workflow statuses when validating a change.

`testDebugUnitTest` uses a mockable `MapProvider`, a monotonic deadline and synthetic locations/incident text. A debug APK is not an update for the signed release. To build a release, provide `SIGNING_STORE` (path to a PKCS#12 file), `SIGNING_PASSWORD` and optionally `APP_VERSION_CODE`. The key alias is `yedidim-filter`. The Actions workflow consumes `RELEASE_KEYSTORE_B64` and `RELEASE_KEYSTORE_PASSWORD` and verifies the signing certificate before uploading the APK. Use the existing signing key; a new key is not interchangeable. Never commit, attach or log the private key or its password.

## Boundaries

No account, backend, metrics or advertising. The notification listener processes only the app explicitly selected in Settings. Journal and settings are local, excluded from backups and device transfers, with Google API key encrypted using Android Keystore. Only the parsed address and origin/destination coordinates are submitted to Google for ETA decisions. Waze receives the address only if the user taps its action. Zone editing uses a Google Maps Static roadmap with a separate user-provided, on-device key. The editor does not send polygon vertices and caps map requests locally at 30 per Pacific day. The optional manual entry grid does not display Google Maps content. Traffic duration is live, while the 30-day on-device journal does not persist that returned duration. JSON export excludes Google geocoded coordinates as well. Do not rely on this app alone for emergency alerts. The Android periodic check is best effort and may run later than 15 minutes; Android cannot alert from the app when its own notifications or execution are blocked.

Privacy and terms are shown in the app and documented in [Privacy](PRIVACY.md) and [Terms](TERMS.md). The developer does not receive data from the running app.
