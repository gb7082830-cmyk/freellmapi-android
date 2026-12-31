# FreeLLMAPI for Android (`co.freellmapi.local`)

Native Android APK packaging of [FreeLLMAPI](https://github.com/tashfeenahmed/freellmapi) `v0.16.92` — runs the router locally on Android (`arm64-v8a`, Android 8.0+ / API 26+) with **no Termux, terminal, or external server required**. Internet access is used directly for provider APIs; the dashboard and proxy remain available at `http://127.0.0.1:3001`.

## Architecture

- **Foreground Service (`NodeServerService`)**: Extracts the bundled `server.mjs`, `client-dist/`, and TLS root bundle (`cert.pem`) on first launch, then runs an embedded Node.js `v26.15.1` runtime (`lib/arm64-v8a/libnode_bin.so`) backed by Node's built-in `node:sqlite` driver.
- **Native UI Shell (`MainActivity`)**: Automatically detects device model, Android version, ABI, display cutout, system dark/light theme, and screen class (`compact`/`phone`/`tablet`/`large`), dynamically adapts WebView zoom, insets, and system bars, and exposes `window.__FREEAPI_DEVICE__` alongside automatic local session auth against `http://127.0.0.1:3001`.
- **Background Availability**: Exposes the unified OpenAI-compatible `/v1` proxy at `http://127.0.0.1:3001/v1` to other local apps while the persistent foreground service notification is active (with a one-tap **Stop** action).

## Building on Android (AGY)

1. Build the client SPA and bundle the server entrypoint:
   ```bash
   npm install --ignore-scripts
   node node_modules/vite/bin/vite.js build client
   ```
2. Run [`build_apk.py`](build_apk.py) to bundle assets, patch ELF native library SONAMEs, compile resources with `aapt2`, compile Java + `d8`, align, and sign with `apksigner`:
   ```bash
   python android/build_apk.py
   ```

## License & Attribution

Built upon [tashfeenahmed/freellmapi](https://github.com/tashfeenahmed/freellmapi), licensed under the [MIT License](../LICENSE).
