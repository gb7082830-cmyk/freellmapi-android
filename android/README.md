# FreeLLMAPI for Android (`co.freellmapi.local`)

Native Android APK packaging of [FreeLLMAPI](https://github.com/tashfeenahmed/freellmapi) `v0.16.92` — runs the router locally on Android (`armeabi-v7a` 32-bit ARM and `arm64-v8a`, Android 8.0+ / API 26+) with **no Termux, terminal, or external server required**. Internet access is used directly for provider APIs; the dashboard and proxy remain available at `http://127.0.0.1:3001`.

## Architecture

- **Foreground Service (`NodeServerService`)**: Extracts the bundled `server.mjs`, `client-dist/`, and TLS root bundle (`cert.pem`) on first launch, then runs an embedded Node.js `v26.15.1` runtime (`lib/arm64-v8a/libnode_bin.so`) backed by Node's built-in `node:sqlite` driver.
- **Native UI Shell (`MainActivity`)**: Automatically detects device model, Android version, ABI, display cutout, system dark/light theme, and screen class (`compact`/`phone`/`tablet`/`large`), dynamically adapts WebView zoom, insets, and system bars, and exposes `window.__FREEAPI_DEVICE__` alongside automatic local session auth against `http://127.0.0.1:3001`.
- **Background Availability**: Exposes the unified OpenAI-compatible `/v1` proxy at `http://127.0.0.1:3001/v1` to other local apps while the persistent foreground service notification is active (with a one-tap **Stop** action).

## Free GitHub Actions release build

The `Android APK release` workflow builds an APK containing both ARM ABIs and attaches it to the selected GitHub release. In **Settings → Secrets and variables → Actions**, configure these repository secrets once so releases remain installable as updates:

- `ANDROID_RELEASE_KEYSTORE_BASE64`
- `ANDROID_RELEASE_KEYSTORE_PASSWORD`
- `ANDROID_RELEASE_KEY_PASSWORD`
- `ANDROID_RELEASE_KEY_ALIAS`

Create a release keystore privately with `keytool -genkeypair -keystore freellmapi-release.jks -alias freellmapi -keyalg RSA -keysize 2048 -validity 10000`, then save its single-line `base64 -w0 freellmapi-release.jks` output as `ANDROID_RELEASE_KEYSTORE_BASE64`. Add the keystore and key passwords as the corresponding password secrets and set the alias secret to `freellmapi`. Keep a secure backup of the keystore; losing it prevents installing future APK updates over existing installs.

Run the workflow from the Actions tab to attach an APK to an existing release, or push a `v*` tag to build and publish automatically.

## License & Attribution

Built upon [tashfeenahmed/freellmapi](https://github.com/tashfeenahmed/freellmapi), licensed under the [MIT License](../LICENSE).
