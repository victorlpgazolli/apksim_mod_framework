# apksim modification framework

Build and runtime pipeline for Android service stubs (e.g. Play Billing, GMS) on **apksim**, without patching the engine binary.

Includes an in-process hook layer (cellular, battery, location, package) and a **desktop Extended Controls app** (Compose Multiplatform) that writes live device settings the hooked app reads on the next API call.

## Folder layout

```text
apksim_mod/
├── shim-core/src/        # Injection runtime (ShimMain, @BindAction / @SystemService annotations)
├── stubs/                # Bindable service stubs (grouped by Kotlin package)
├── system/               # SystemService hooks (@SystemService) + HookControls
│   └── com/apksim/
│       ├── controls/     # HookControls — reads ~/.apksim/controls.json
│       └── hooks/        # FixedLocation, BatteryProperties, BatterySticky, PhoneCellular, PackageLog
├── controls/             # Desktop Extended Controls app (KMP + Compose Multiplatform)
│   ├── shared/           # ControlsSnapshot schema + ControlsStore (JSON save/load)
│   └── desktop/          # Compose UI (Cellular / Battery / Location / …)
├── scripts/
│   ├── generate_index.py # Scans stubs/ and system/, emits JSON + AndroidManifest.xml
│   ├── build.sh          # Compiles shim-core, stubs, okhttp-shadow, stub APKs and test_app.apk
│   ├── apksim-shim       # CLI wrapper: install stubs and run any APK (run / smoke)
│   └── install_ca.sh     # Install a MITM CA into the apksim sysroot trust store
├── test_app/             # Kotlin smoke-test app (MainActivity)
└── build/                # Generated artifacts (jars, index JSON, stub APKs, test_app.apk)
```

## Desktop Extended Controls app

A Kotlin Multiplatform desktop app (Compose Multiplatform) that plays the role of the Android Emulator’s “Extended Controls” for apksim. It edits device-level settings and persists them to **`~/.apksim/controls.json`**. Hooks running inside the apksim process re-read that file on every API call (mtime-cached), so changes take effect the **next time the app asks** — no restart required.

### What it controls

| Section | Fields written to `controls.json` | Consumed by |
|---|---|---|
| **Location** | enabled, latitude, longitude, altitude, accuracy | `FixedLocationHook` → `LocationManager.getLastKnownLocation` |
| **Battery** | level, scale, status, health, plugged, voltage, temperature, technology, charging | `BatteryStickyHook` (sticky `ACTION_BATTERY_CHANGED`) + `BatteryPropertiesHook` (`BatteryManager` / `IBatteryStats.isCharging`) |
| **Cellular** | networkType, dataNetworkType, voiceNetworkType, signalDbm, voice/data state, roaming, metered, operator names/codes | `PhoneCellularHook` → `TelephonyManager` via `ITelephony` |
| **Network** | enabled, host, port, nonProxyHosts | Local `NetworkCapture` proxy (always on) + optional external MITM chain; request log → desktop Network list |
| **Fingerprint** | *(coming soon)* | — |
| **Record** | *(coming soon)* | — |

### How the pipeline works

```text
┌─────────────────────────┐     writes      ┌──────────────────────────────┐
│  Apksim Controls (GUI)  │ ──────────────► │  ~/.apksim/controls.json     │
│  controls/ (desktop)    │   Save button   │  (host HOME)                 │
└─────────────────────────┘                 └──────────────┬───────────────┘
                                                           │ read (mtime cache)
                                                           ▼
┌─────────────────────────┐   injects -D    ┌──────────────────────────────┐
│  scripts/apksim-shim    │ ──────────────► │  apksim process              │
│  (host launcher)        │  apksim.        │  ShimMain + system hooks     │
└─────────────────────────┘  controls.path  │  (HookControls per call)     │
                                            └──────────────┬───────────────┘
                                                           │ next API call
                                                           ▼
                                            ┌──────────────────────────────┐
                                            │  Target app sees configured  │
                                            │  location / battery / network│
                                            └──────────────────────────────┘
```

1. **`scripts/apksim-shim`** starts apksim with the stub classpath and injects  
   `-Dapksim.controls.path=${HOME}/.apksim/controls.json` (host HOME — apksim remaps HOME into the instance sandbox, so the path must be absolute on the host).
2. **`ShimMain`** installs every `@SystemService` hook into droidsim’s `ServiceRegistry` before the app runs.
3. **Hooks** call `HookControls.location() / battery() / cellular()` on each relevant API. The reader resolves the path (`-Dapksim.controls.path` → `$APKSIM_CONTROLS` → `~/.apksim/controls.json`), reloads only when the file mtime changes, and falls back to built-in defaults if the file is missing or invalid.
4. **The desktop app** edits the same JSON. Hit **Save**; the running app picks up the new values on its next location/battery/telephony call.

### Build and run the desktop app

```bash
cd controls

# Dev run
./gradlew :desktop:run

# macOS DMG / Windows MSI / Linux Deb
./gradlew packageDmg      # → desktop/build/compose/binaries/main/dmg/ApksimControls-1.0.0.dmg
./gradlew packageMsi
./gradlew packageDeb
```

Requirements: JDK 17+, network access for Gradle dependencies (Kotlin 2.2.10, Compose Multiplatform 1.8.2).

### Using it

1. Launch **Apksim Controls** (from the DMG or `./gradlew :desktop:run`).
2. Pick a section on the left rail (Location, Battery, Cellular, …) and edit the fields.
3. Click **Save** — the file is written to `~/.apksim/controls.json`.
4. Start (or keep running) your apksim app via `scripts/apksim-shim run …`. The next API call that goes through a hooked service returns the configured values.

If no config file exists, hooks use defaults that match the smoke suite (São Paulo coords, battery full/LTE), so tests pass without any GUI interaction.

### Network proxy + live request list

The **Network** section has two parts:

1. **HTTP requests list** — live capture of every request the app makes. Columns: **Method**, **URL**, **Size**. Click a row to see the **raw HTTP request** (request line, headers, body) as plain text. Backed by `~/.apksim/network-log.jsonl` (one JSON object per line: `id`, `ts`, `method`, `url`, **`size`**, **`raw`**). The panel polls the file every 500 ms; **Clear** truncates it.

2. **Proxy / chain** — writes `network.enabled`, `network.host`, `network.port`, `network.nonProxyHosts`. On launch, `ShimMain` starts a local **`NetworkCapture`** proxy on `127.0.0.1:<ephemeral>` and installs a dedicated `ProxySelector` (Android clears `http.proxyHost` after network init, so system properties alone are unreliable). All non-bypassed HTTP(S) traffic goes through the capture, which:

   - appends each request to `network-log.jsonl` (raw bytes preserved),
   - forwards upstream — directly, or through the configured external MITM proxy when `enabled=true`,
   - returns a synthetic `200 apksim-capture` if the origin is unreachable (offline smoke still passes).

`apksim-shim` injects `-Dapksim.network.log=${HOME}/.apksim/network-log.jsonl`.

Pair with a MITM proxy (mitmproxy, Charles, …) and install its CA into the apksim trust store:

```bash
# Install a PEM CA into sysroot conscrypt cacerts + legacy security/cacerts
bash scripts/install_ca.sh /path/to/mitmproxy-ca-cert.pem
```

### Certificate pinning bypass (OkHttp)

Apps that bundle OkHttp pin server certificates via `okhttp3.CertificatePinner`. The build packages `build/okhttp-shadow.jar` (shadow `CertificatePinner` + no-op `CertificateChainCleaner`) and `apksim-shim` stages it in the sysroot, then passes `-Dapksim.okhttp.shadow=…`. At startup `OkHttpShadowInject` prepends that jar to the **app PathClassLoader**’s `dexElements`, so app code resolves the shadow instead of the APK’s real pinner (parent-first / dexElements-first). `check()` never throws; `CertificateChainCleaner.clean()` returns the chain unchanged.

## Adding or removing a stub

1. **Add**: create a `.kt` file under `stubs/` (bindable services with `@BindAction("...")`) or `system/` (system services with `@SystemService("...")`). A class may carry multiple `@SystemService` annotations (the annotation is `@Repeatable`); each becomes its own `systemHooks` index entry.
2. **Remove**: delete the corresponding `.kt` file.
3. Run `bash scripts/build.sh` again. `generate_index.py` refreshes `META-INF/apksim-stubs.json`, the per-package manifests, and `packages.txt` used to build and sign `build/stub-apks/<pkg>.apk`.

## Building

Prerequisites: `kotlinc`, `python3`, `keytool`, `zip`, Android SDK Build-Tools `34.0.0` + `platforms/android-34`.

```bash
bash scripts/build.sh
```

Artifacts in `build/`:

- `shim-core.jar`
- `stubs.jar` and `apksim-stubs.json`
- `okhttp-shadow.jar` (OkHttp CertificatePinner pin-bypass shadow)
- `stub-apks/*.apk` (one signed APK per discovered package)
- `test_app.apk`

## Running

```bash
# Smoke test (headless, exits on its own — CI / validation)
bash scripts/apksim-shim smoke build/test_app.apk

# Interactive real app: host window stays open, stubs active
bash scripts/apksim-shim run ~/projects/opensource/subterfuge/androidApp/build/intermediates/apk/debug/androidApp-debug.apk

# Same, with a dedicated instance and extra droidsim flags
bash scripts/apksim-shim run path/to/app.apk com.example.app my-instance -- --activity=.MainActivity
```

In `run` mode the wrapper injects `--set classpath=stubs.jar:shim-core.jar:droidsim-bootstrap.jar`, `--main com.apksim.shim.ShimMain` and `--vm-option -Dapksim.stubs.index=...` (plus `-Dapksim.controls.path=...`, `-Dapksim.network.log=...` and `-Dapksim.okhttp.shadow=...`) — same as smoke — but **without** `--headless --exit-after-launch --timeout`. It opens the window (`--window`) and the process stays alive until you close it.

### Manual UI of `test_app`

With `run` (window), `test_app` shows buttons:

1. getPackageInfo (vending + gms)
2. resolveService (billing)
3. bind + transact billing (implicit)
4. bind + transact GMS (explicit)
5. getLastKnownLocation fixed
6. sticky BATTERY_CHANGED (level/status)
7. BatteryManager capacity / isCharging
8. TelephonyManager networkType
9. CertificatePinner pin bypass
10. Proxy → local capture (capture.port / proxy props)
11. HTTP capture (GET/POST → network-log.jsonl)
12. ▶ Run all / Clear log

Each button prints the result to the on-screen log area and to logcat (`SHIM_TEST`, `PASS [...]`). Smoke still auto-runs the suite in `onCreate` so CI can find `SHIM_TEST_PASS [n/12]` (12 tests; auto suite runs 10, then async billing/GMS complete the rest).

Stubs (billing, GMS, fixed location, `package` hooks) stay active; an app that does not use those APIs simply does not see them.

## Real-world test results (apksim_engine)

| Scenario | Result |
|---|---|
| `getPackageInfo(com.android.vending)` + meta `com.apksim.stub` | PASS |
| `getPackageInfo(com.google.android.gms)` + meta `com.apksim.stub` | PASS |
| `resolveService(InAppBillingService.BIND)` | PASS |
| Implicit `bindService` (billing) + `transact(1)` round-trip | PASS (`KOTLIN_STUB_BILLING_OK`) |
| Explicit `bindService` (GMS component) + `transact(1)` round-trip | PASS (`KOTLIN_STUB_GMS_OK`) |
| `getLastKnownLocation(gps)` via `@SystemService("location")` | PASS (`-23.5505, -46.6333`) |
| Sticky `ACTION_BATTERY_CHANGED` via `BatteryStickyHook` | PASS (`level=100 status=5`) |
| `BatteryManager.getLongProperty(CAPACITY)` + `isCharging` | PASS (`capacity=100 charging=true`) |
| `TelephonyManager.getNetworkType` / `getDataNetworkType` | PASS (`13` LTE) |
| Hook `@SystemService("package")` on `IPackageManager.getPackageInfo` | PASS (`PKG_HOOK` log) |
| `okhttp3.CertificatePinner` shadow (check no-op + cleaner passthrough) | PASS |
| Proxy → local capture (`apksim.network.capture.port` / ProxySelector) | PASS |
| HTTP GET+POST captured in `network-log.jsonl` (raw request logged) | PASS |
| Custom `~/.apksim/controls.json` → hooks return edited values | PASS (e.g. lat `-22.9068`, level `42`, network `20`) |
| Plug-and-play: remove `GmsCoreStubService.kt` → rebuild | GMS absent (`NameNotFoundException`, bind=false), billing OK |
| Plug-and-play: restore → rebuild | 12/12 PASS again |
| SHA-256 `droidsim-bootstrap.jar` | `98ac0ac77cfc873a8fc506e23d68edbf01f088bf5aa44569ca371f36bb4ea463` intact |

Look for `SHIM_TEST_PASS [n/12]` on the `SHIM_TEST` tag in the run log (smoke mode).
