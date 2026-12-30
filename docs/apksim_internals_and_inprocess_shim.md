# `apksim` (`droidsim`) Internals and In-Process Stub Injection via Classpath Shim

> Detailed technical document recording all findings about the internal architecture of `apksim` (`droidsim`) on macOS, the experiments run, the full commands used, the real logs extracted, and the explanation of the *why* and *how* each mechanism works.

- **Date:** 2026-12-29
- **Environment:** macOS (arm64), OpenJDK 17, Android SDK Build-Tools `34.0.0`, Platform `android-34`
- **Analyzed `apksim` package:** `~/.android/cli/packs/1.1.17205650/apksim/` (`aosp_tag=android-17.0.0_r1`, `android_release=17`, `api=37`)
- **Demo project created:** `/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/`
- **Final goal achieved:** Make a test APK (`com.example.vendingcheck`) detect the Play Store (`com.android.vending`), resolve its `Intent`s (`resolveService` and `resolveActivity`), run `bindService(...)`, receive `onServiceConnected(...)`, and complete a real `IBinder.transact(...)` call returning data **in the same process**, **without modifying the original `droidsim-bootstrap.jar`** and **without mirroring the `DROIDSIM_SYSROOT`**.

---

## Table of Contents

1. [The real architecture of `apksim` (`droidsim`)](#1-the-real-architecture-of-apksim-droidsim)
2. [Inspection of the tools and binaries](#2-inspection-of-the-tools-and-binaries)
3. [What the decompiled code revealed](#3-what-the-decompiled-code-revealed)
4. [Experiment 1: Test app + Play Store stub APK](#4-experiment-1-test-app--play-store-stub-apk)
5. [Architectural evaluation: Mirrored `DROIDSIM_SYSROOT` vs. `--set classpath` + `--main`](#5-architectural-evaluation-mirrored-droidsim_sysroot-vs---set-classpath----main)
6. [Experiment 2: In-process shim (`ShimMain`) with a `transact()` round-trip call](#6-experiment-2-in-process-shim-shimmain-with-a-transact-round-trip-call)
7. [Integrity verification of `droidsim-bootstrap.jar`](#7-integrity-verification-of-droidsim-bootstrapjar)
8. [How to extend this pattern to other services](#8-how-to-extend-this-pattern-to-other-services)

---

## 1. The real architecture of `apksim` (`droidsim`)

`apksim` (internally called `droidsim`) does **not** start a VM or a QEMU emulator. It runs Android bytecode directly on the macOS host by combining:

- **Native host ART runtime:** `${H}/lib64/libart.dylib`
- **Native JNI/framework bridge layer:** `${H}/lib64/droidsim/libandroid_runtime.dylib`
- **Embedded Java bootstrap / `system_server`:** `${SYSROOT}/system/framework/droidsim-bootstrap.jar` (containing `classes.dex` with the `com.droidsim.*` classes)
- **Read-only sysroot:** `/Users/victorgazolli/.android/cli/packs/1.1.17205650/apksim/lib/apksim/sysroot`
  - Has no `system/app/`, `system/priv-app/`, `product/` or `system/etc/permissions/`.
  - Contains `build.prop`, `droidsim.prop`, `system/etc/{classpaths,compatconfig,font_fallback.xml,fonts.xml}`, `system/fonts`, `system/framework` and `apex/com.android.*`.
- **Per-instance read-write sandbox:** `~/.apksim/run/<instance>/`
  - Simulates `/data`, `/sdcard`, `/storage`, `/mnt`, `/cache`, plus `launcher.conf` and `control.sock`.
  - The installed package registry lives in `data/system/packages.json` (with a lock at `data/system/packages.json.lock`).

### Why the default `apksim` has no Play Store (`com.android.vending`) or GMS (`com.google.android.gms`)

There is no network check or hardcoded blacklist:

1. `PackageService` delegates all queries (`getPackageInfo`, `getInstalledPackages`, `resolveService`, `resolveActivity`, etc.) to `InstalledPackages.current()`.
2. `InstalledPackages.current()` returns only the synthetic `android` package (pointing to `framework-res.apk`) **plus** the APKs registered in `data/system/packages.json` (and, optionally, a shared WebView APK via `setSharedWebViewApk`).
3. There are no `etc/permissions/*.xml` files in the `SYSROOT`; features come from `com.droidsim.pm.SystemFeatures`.
4. Since a normal app runs in an instance that has only itself installed, any query for `com.android.vending` or `com.google.android.gms` returns `NameNotFoundException` / `null`.

---

## 2. Inspection of the tools and binaries

### 2.1 Workspace and Android SDK tool verification

**Command executed:**
```bash
ls -la && which apksim javac java python3 aapt2 d8 apksigner zipalign keytool 2>&1; ls -la ~/.android/cli/packs/1.1.17205650/apksim/bin/ 2>&1; ls -la ~/Library/Android/sdk/build-tools/ 2>&1; ls -la ~/Library/Android/sdk/platforms/ 2>&1
```

**Relevant output:**
- `javac` / `java` / `keytool`: `/opt/homebrew/opt/openjdk@17/bin/`
- `python3`: `/opt/homebrew/bin/python3`
- `build-tools`: `28.0.3`, `29.0.2`, `30.0.2`, `30.0.3`, `31.0.0`, `33.0.0`, `34.0.0`, `35.0.0`, `36.0.0`
- `platforms`: `android-28` through `android-36`
- `apksim`: not on the `PATH`

### 2.2 Inspection of the `apksim` pack directory and `DIST`

**Commands executed:**
```bash
ls -la ~/.android/cli/packs/1.1.17205650/apksim/bin/ ~/.apksim/run/ /tmp/droidsim_src/sources/com/droidsim/pm/ 2>&1; ~/.android/cli/packs/1.1.17205650/apksim/bin/apksim --help 2>&1 | head -n 60
```
```text
To use apksim, call android apksim
```

```bash
cat ~/.android/cli/packs/1.1.17205650/apksim/lib/apksim/DIST
```
```text
# apksim Bazel packaged tree (//:apksim_dist, docs/BAZEL.md).
version=0.1.0-bazel
commit=bazel
aosp_tag=android-17.0.0_r1
lunch=aosp_cf_x86_64_phone-cp2a-userdebug
android_release=17
api=37
```

Note: the wrapper `~/.android/cli/packs/1.1.17205650/apksim/bin/apksim` points to `../lib/apksim/tools/apksim` and refuses direct execution saying `To use apksim, call android apksim`, while `android` (`~/.local/bin/android`) did not expose the `apksim` subcommand in this version (`android 'apksim' is not a valid command`). The **real launcher** lives at:

```text
/Users/victorgazolli/.android/cli/packs/1.1.17205650/apksim/lib/apksim/host/bin/apksim_engine
```

### 2.3 `apksim_engine` options

**Command executed:**
```bash
~/.android/cli/packs/1.1.17205650/apksim/lib/apksim/host/bin/apksim_engine --help 2>&1 | head -n 40
```

**Full output:**
```text
usage: droidsim_launcher [options] [--] [args for main...]
  --config FILE           config file (default: $DROIDSIM_LAUNCHER_CONFIG)
  --set KEY=VALUE         extra config line, applied after the file (repeatable)
  --instance NAME         instance sandbox <instance_root>/NAME (default: default)
  --instance-root DIR     parent of the instances (default: $DROIDSIM_ROOT/run)
  --main CLASS            override main_class
  --vm-option OPT         extra JavaVM option (repeatable)
  --check-jni             add -Xcheck:jni
  --jdwp PORT             listen for a debugger on 127.0.0.1:PORT (suspend=y)
  --jdwp-nosuspend        with --jdwp: don't wait for the debugger
  --native-classes CSV    replace native_classes ("*" = all known)
  --graphics-classes CSV  replace graphics_native_classes ("" = none)
  --list-native-classes   print the core classes the runtime can register, exit
  --getprop               seed the system properties, print them all, exit
  --trace-services[=FILE] trace every fake-service call to FILE and write the
                          UNIMPL report (FILE.trace -> FILE.report) on exit
                          (default FILE: <instance>/data/local/tmp/
                          droidsim-services.trace; relative: to the instance)
  --control-socket VALUE  auto (default: on with --run=), on, off or a path; the
                          socket is <instance>/control.sock (tools/droidsim ctl)
  --log-buffer-lines N    lines kept by the in-process log buffer (default 20000)
  --dry-run               print the effective VM options and exit
  -v, --verbose           print what the launcher does (to stderr)
Config syntax: docs/LAUNCHER.md.
```

> **Key point:** The `--set KEY=VALUE` and `--main CLASS` flags are what made the clean solution possible without changing any file in the `apksim` pack.

---

## 3. What the decompiled code revealed

From `/tmp/droidsim_src/sources/com/droidsim/` (decompiled from `droidsim-bootstrap.jar` with `jadx`), the critical classes were analyzed:

### 3.1 `Bootstrap.java` and `PmCommand.java` — Execution modes

`com.droidsim.Bootstrap.mainImpl(String[] args)` dispatches into four modes:

1. **PM mode** (`PmCommand.isPmMode(args)`): `--install [-d] APK [SPLIT_APK...]`, `--uninstall PKG`, `--list-packages [--json]`.
   - In other words: **there is no need to edit `packages.json` by hand** — `apksim_engine` itself installs multiple APKs into the same instance via `-- --install /absolute/path/app.apk`.
2. **App mode** (`AppRunner.isRunMode(args)`): `--run=<packageName>`, with useful flags such as `--headless`, `--exit-after-launch`, `--timeout=SEC`, `--activity=...`, `--exit-after-bind`.
3. **Instrumentation mode** (`AmInstrumentation.isInstrumentMode(args)`).
4. **Test mode** (`--test=...`, `--list-tests`).

### 3.2 `InstalledPackages.java` and `PackageDb.java` — On-disk APK validation

In the `InstalledPackages.parse(...)` method, the runtime reads `baseApk` from `data/system/packages.json` and runs `ApkInstaller.parseFull(...)`, validating:

```java
if (!name.equals(pp.getPackageName())) {
    throw new IOException("APK is " + pp.getPackageName() + ", DB says " + name);
}
```

Therefore, for a package to exist in the `PackageManager`, there must be a real/stub APK whose `AndroidManifest.xml` declares that exact `package`.

Regarding signatures:
- `hasSigningCertificate(...)` and `checkSignatures(...)` read `signingCertSha256` from `packages.json`.
- `ensureSigning()` (triggered by `GET_SIGNATURES` / `GET_SIGNING_CERTIFICATES`) reads the certificates directly from inside the `base.apk`.

### 3.3 `ActiveServices.java` and `AppProviders.java` — The single-process limit

Even after installing a second APK (`com.android.vending`) into the same `packages.json`, **cross-package executable components are blocked**:

In `ActiveServices.resolve(...)` (`ActiveServices.java`, lines 163–171):
```java
ServiceInfo si = ris.get(0).serviceInfo;
AppProcess p = AppProcess.current();
if (p == null || !p.hostsPackage(si.packageName)) {
    Log.w(TAG, what + " " + si.packageName + "/" + si.name + ": not the running app (" + (p == null ? "none" : p.packageName) + "); droidsim runs one app per process");
    return null;
}
```

In `AppProviders.getContentProvider(...)` (`AppProviders.java`, lines 41–45):
```java
AppProcess p = AppProcess.current();
if (p == null || !p.hostsPackage(pi.packageName)) {
    refuse(authority, "provider of " + pi.packageName + ", which isn't running (droidsim runs one app)");
    return null;
}
```

And in `AppProcess.hostsPackage(String pkg)` (`AppProcess.java`, lines 293–303), it only returns `true` for the package that is running itself (or the active instrumentation package).

### 3.4 `FakeServices.java` and `ServiceRegistry.java` — The ideal hook point

Inspecting `FakeServices.java` (lines 83–100):
```java
public static synchronized void install() {
    if (sInstalled) {
        return;
    }
    PropertyInvalidatedCache.disableForTestMode();
    ServiceRegistry r = ServiceRegistry.install();
    ...
    handWritten(r, "activity", IActivityManager.class, new ActivityService());
    ...
}
```

And in `ServiceRegistry.java`:
- `ServiceRegistry.get()` returns the singleton.
- `ServiceRegistry.get().lookup("activity")` returns the `IBinder` of the `ActivityService`.
- `ServiceRegistry.get().put("activity", wrapperBinder)` replaces the binder registered in `mServices` (an in-memory concurrent map).
- Since `FakeServices.install()` is idempotent (`if (sInstalled) return;`), if our `ShimMain` calls `FakeServices.install()`, replaces `"activity"`, and only then calls `Bootstrap.main(args)`, the `Bootstrap` **will not** overwrite our hook!

### 3.5 Signature of `IServiceConnection.connected` in Android 17 (API 37)

**Command executed to confirm the signature:**
```bash
grep -n -C 2 "\.connected(" /tmp/droidsim_src/sources/com/droidsim/am/ActiveServices.java
```

**Output:**
```text
677-    private void connect(ServiceRecord r, Connection c, IBinder binder) {
678-        try {
679-            c.conn.connected(r.name, binder, (IBinderSession) null, false);
680-        } catch (RemoteException e) {
681-            Log.w(TAG, "connected " + r.shortName, e);
--
701-                Connection c = (Connection) it.next();
702-                try {
703-                    c.conn.connected(r.name, (IBinder) null, (IBinderSession) null, true);
704-                } catch (RemoteException e) {
705-                    Log.w(TAG, "connected(dead) " + r.shortName, e);
```

In Android 17, `IServiceConnection.connected` has **4 parameters**:
```java
connected(ComponentName name, IBinder service, IBinderSession session, boolean dead)
```
(in earlier Android versions there were only 3, without `IBinderSession`).

---

## 4. Experiment 1: Test app + Play Store stub APK

### 4.1 Structure created

```text
/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/
├── build.sh
├── stub_vending/
│   ├── AndroidManifest.xml
│   └── src/com/android/vending/
│       ├── BillingStubService.java
│       └── MarketStubActivity.java
├── test_app/
│   ├── AndroidManifest.xml
│   └── src/com/example/vendingcheck/
│       └── MainActivity.java
└── shim/
    └── src/com/meushim/
        └── ShimMain.java
```

### 4.2 Stub APK manifest (`stub_vending/AndroidManifest.xml`)

Declares `package="com.android.vending"`, `versionCode="84122200"`, `versionName="41.2.22"`, `meta-data` `com.droidsim.stub="true"`, an activity for `market://details` and a service for `com.android.vending.billing.InAppBillingService.BIND`.

### 4.3 Initial build of the two APKs

**Command executed:**
```bash
bash /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build.sh
```

**Output:**
```text
=== Building stub_vending ===
warning: [options] system modules path not set in conjunction with -source 11
1 warning
Built: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/stub_vending.apk
=== Building test_app ===
warning: [options] system modules path not set in conjunction with -source 11
Note: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/test_app/src/com/example/vendingcheck/MainActivity.java uses or overrides a deprecated API.
Note: Recompile with -Xlint:deprecation for details.
1 warning
Built: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/test_app.apk
```

### 4.4 Execution BEFORE installing the stub

**Commands executed:**
```bash
ENGINE=~/.android/cli/packs/1.1.17205650/apksim/lib/apksim/host/bin/apksim_engine
CONF=/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/launcher.conf
sed 's/^instance = .*/instance = vending_stub_demo/' ~/.apksim/run/org.khronos.openxr.hello_xr.opengles/launcher.conf > "$CONF"
rm -rf ~/.apksim/run/vending_stub_demo
echo "=== Installing test_app.apk ==="
"$ENGINE" --config "$CONF" -- --install /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/test_app.apk
echo "=== Running test_app (BEFORE stub) ==="
"$ENGINE" --config "$CONF" -- --run=com.example.vendingcheck --headless --exit-after-launch --timeout=15 2>&1 | grep -E "VENDING_CHECK|droidsim-services|droidsim-pm|DROIDSIM-RUN"
```

**Extracted logs (BEFORE):**
```text
Success: com.example.vendingcheck uid=10000 versionCode=1 path=/data/app/com.example.vendingcheck-I9XkfDx00b6C1rlbjvkQXw
12-29 18:16:55.551 10802 339505 I droidsim-pm: packages: [android, com.example.vendingcheck] (1 parsed) in 14 ms
DROIDSIM-RUN entry component=com.example.vendingcheck/.MainActivity how=MAIN/LAUNCHER
DROIDSIM-RUN renderer=software
DROIDSIM-RUN bound pkg=com.example.vendingcheck process=com.example.vendingcheck uid=10000 myUid=10000 pid=10802 providers=0 onCreate=true bind_ms=90 total_ms=155
DROIDSIM-RUN launched component=com.example.vendingcheck/.MainActivity task=1 pkg=com.example.vendingcheck
12-29 18:16:55.706 10802 339505 I VENDING_CHECK: [1] getPackageInfo(com.android.vending) = NOT_FOUND (com.android.vending)
12-29 18:16:55.706 10802 339505 I VENDING_CHECK: [2] resolveService(InAppBillingService.BIND) = NULL
12-29 18:16:55.706 10802 339505 I VENDING_CHECK: [3] resolveActivity(market://details) = NULL
12-29 18:16:55.707 10802 339505 W droidsim-services: bindService act=com.android.vending.billing.InAppBillingService.BIND xflg=0x4 pkg=com.android.vending: no such service
12-29 18:16:55.707 10802 339505 I VENDING_CHECK: [4] bindService(InAppBillingService.BIND) returned false
12-29 18:16:55.723 10802 339505 I VENDING_CHECK: CHECK_DONE
DROIDSIM-RUN resumed component=com.example.vendingcheck/.MainActivity task=1 launch_ms=42
DROIDSIM-RUN idle component=com.example.vendingcheck/.MainActivity state=RESUMED idle_ms=92
DROIDSIM-RUN exit status=0
```

### 4.5 Installing `stub_vending.apk` and running AFTER (without the shim)

**Commands executed:**
```bash
ENGINE=~/.android/cli/packs/1.1.17205650/apksim/lib/apksim/host/bin/apksim_engine
CONF=/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/launcher.conf
echo "=== Installing stub_vending.apk ==="
"$ENGINE" --config "$CONF" -- --install /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/stub_vending.apk 2>&1 | grep -E "Success|Failure|droidsim: install"
echo "=== Listing installed packages ==="
"$ENGINE" --config "$CONF" -- --list-packages 2>&1 | grep "^package:"
echo "=== Running test_app (AFTER stub) ==="
"$ENGINE" --config "$CONF" -- --run=com.example.vendingcheck --headless --exit-after-launch --timeout=15 2>&1 | grep -E "VENDING_CHECK|droidsim-services|droidsim-pm|DROIDSIM-RUN"
```

**Extracted logs (AFTER the stub, still without the shim):**
```text
=== Installing stub_vending.apk ===
12-29 18:17:07.016 10820 339662 I droidsim: install: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/stub_vending.apk -> com.android.vending versionCode=84122200 certs=[E06B518CD07CADE47A96F6A682E1C5696EF980A3A61BC4E8FF4EAF4F6598F8BD]
12-29 18:17:07.020 10820 339662 I droidsim: install: com.android.vending uid=10001 at /Users/victorgazolli/.apksim/run/vending_stub_demo/data/app/com.android.vending-dfqERD2PwFPJOJqsRAjI5g in 6 ms
Success: com.android.vending uid=10001 versionCode=84122200 path=/data/app/com.android.vending-dfqERD2PwFPJOJqsRAjI5g
=== Listing installed packages ===
package:com.android.vending uid:10001 versionCode:84122200 path:/data/app/com.android.vending-dfqERD2PwFPJOJqsRAjI5g/base.apk
package:com.example.vendingcheck uid:10000 versionCode:1 path:/data/app/com.example.vendingcheck-I9XkfDx00b6C1rlbjvkQXw/base.apk
=== Running test_app (AFTER stub) ===
12-29 18:17:07.360 10825 339703 I droidsim-pm: packages: [android, com.android.vending, com.example.vendingcheck] (2 parsed) in 14 ms
DROIDSIM-RUN entry component=com.example.vendingcheck/.MainActivity how=MAIN/LAUNCHER
DROIDSIM-RUN renderer=software
DROIDSIM-RUN bound pkg=com.example.vendingcheck process=com.example.vendingcheck uid=10000 myUid=10000 pid=10825 providers=0 onCreate=true bind_ms=18 total_ms=66
DROIDSIM-RUN launched component=com.example.vendingcheck/.MainActivity task=1 pkg=com.example.vendingcheck
12-29 18:17:07.413 10825 339703 I VENDING_CHECK: [1] getPackageInfo(com.android.vending) = FOUND versionName=41.2.22 versionCode=84122200 stubMeta=true
12-29 18:17:07.413 10825 339703 I VENDING_CHECK: [2] resolveService(InAppBillingService.BIND) = FOUND com.android.vending/com.android.vending.BillingStubService
12-29 18:17:07.413 10825 339703 I VENDING_CHECK: [3] resolveActivity(market://details) = FOUND com.android.vending/com.android.vending.MarketStubActivity
12-29 18:17:07.413 10825 339703 W droidsim-services: bindService com.android.vending/com.android.vending.BillingStubService: not the running app (com.example.vendingcheck); droidsim runs one app per process
12-29 18:17:07.413 10825 339703 I VENDING_CHECK: [4] bindService(InAppBillingService.BIND) returned false
12-29 18:17:07.416 10825 339703 I VENDING_CHECK: CHECK_DONE
DROIDSIM-RUN resumed component=com.example.vendingcheck/.MainActivity task=1 launch_ms=10
DROIDSIM-RUN idle component=com.example.vendingcheck/.MainActivity state=RESUMED idle_ms=46
DROIDSIM-RUN exit status=0
```

Notice the subtle and revealing change on line `[4]`:
- **Before:** `bindService ...: no such service`
- **After:** `bindService com.android.vending/com.android.vending.BillingStubService: not the running app (com.example.vendingcheck); droidsim runs one app per process`

In other words: the `PackageManager` already found everything, but `ActiveServices` refused the bind because of the single-process limit.

---

## 5. Architectural evaluation: Mirrored `DROIDSIM_SYSROOT` vs. `--set classpath` + `--main`

### Why mirroring `DROIDSIM_SYSROOT` and replacing `droidsim-bootstrap.jar` is not the best path
1. **Breaks the boot if the JAR is swapped for a partial `classes.dex`:** `droidsim-bootstrap.jar` contains `com.droidsim.Bootstrap`, `AppRunner` and all the services. A JAR with only `ActiveServices` causes `ClassNotFoundException` — it would be necessary to merge it with a copy of the original JAR.
2. **Fragile maintenance:** recompiling `ActiveServices.java` (812 lines decompiled by `jadx`) requires manual fixes to lambdas/generics/`try-catch` and may break with every `apksim` update.

### Why Approach A (`--set classpath` + `--main` + `Proxy` on the `ServiceRegistry`) is superior
1. **Zero symlinks and zero copy of the `SYSROOT`.**
2. **Zero modification or merging of the original `droidsim-bootstrap.jar`** (SHA-256 intact).
3. **Zero recompilation of `droidsim` decompiled classes.**
4. `ShimMain` compiles using only the SDK's `android.jar` + standard Java reflection (`Class.forName` / `Proxy.newProxyInstance`).
5. Works for **any APK** without changing the target app.

*(Alternative B, if some day it becomes necessary to change internal logic that does not go through the `ServiceRegistry`: use `--set classpath=shim.jar:droidsim-bootstrap.jar` to shadow a specific class via `PathClassLoader` order, still without mirroring the `SYSROOT`.)*

---

## 6. Experiment 2: In-process shim (`ShimMain`) with a `transact()` round-trip call

### 6.1 How `ShimMain` works

1. `ShimMain.main(args)` invokes `com.droidsim.services.FakeServices.install()`.
2. Retrieves the singleton `com.droidsim.services.ServiceRegistry.get()` and fetches the original `IBinder` of `"activity"`.
3. Wraps the local `IActivityManager` with a `java.lang.reflect.Proxy`.
   - If the method is `bindService` or `bindServiceInstance` with an `Intent` for `com.android.vending` + `com.android.vending.billing.InAppBillingService.BIND`, it creates an in-process stub `Binder` whose `onTransact` responds to code `1` (`TRANSACTION_PING_BILLING`) by reading `apiVersion` and `callingPkg` from the `Parcel` and returning `STUB_BILLING_OK(apiVersion=3, pkg=com.example.vendingcheck, store=41.2.22)`.
   - Delivers that `IBinder` by calling `IServiceConnection.connected(cn, stubBinder, null, false)` (with a fallback to the 3-argument overload).
   - If it is an `unbindService` of a stub connection registered in `sStubConnections`, removes it and returns `true`.
   - Any other call is delegated directly to the original `IActivityManager`.
4. Registers the `wrapperBinder` in the `ServiceRegistry` with `put("activity", wrapperBinder)`.
5. Calls `com.droidsim.Bootstrap.main(args)`.

The `test_app`'s `MainActivity.java` was also updated to make a real call inside `onServiceConnected(...)`:
```java
data.writeInterfaceToken(STUB_DESCRIPTOR);
data.writeInt(3);
data.writeString(getPackageName());
boolean ok = service.transact(TRANSACTION_PING_BILLING, data, reply, 0);
reply.readException();
String result = reply.readString();
```

### 6.2 Build of `shim.jar` and the APKs

**Command executed:**
```bash
bash /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build.sh
```

**Output:**
```text
=== Building stub_vending ===
warning: [options] system modules path not set in conjunction with -source 11
1 warning
Built: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/stub_vending.apk
=== Building test_app ===
warning: [options] system modules path not set in conjunction with -source 11
Note: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/test_app/src/com/example/vendingcheck/MainActivity.java uses or overrides a deprecated API.
Note: Recompile with -Xlint:deprecation for details.
1 warning
Built: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/test_app.apk
=== Building shim.jar ===
warning: [options] system modules path not set in conjunction with -source 11
1 warning
Built: /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/shim.jar
```

### 6.3 First run (discovery of the Android 17 signature)

**Command executed:**
```bash
ENGINE=~/.android/cli/packs/1.1.17205650/apksim/lib/apksim/host/bin/apksim_engine
ORIG_JAR=/Users/victorgazolli/.android/cli/packs/1.1.17205650/apksim/lib/apksim/sysroot/system/framework/droidsim-bootstrap.jar
SHIM_JAR=/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/shim.jar
CONF=/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/launcher.conf

echo "=== Original droidsim-bootstrap.jar SHA-256 (BEFORE) ==="
shasum -a 256 "$ORIG_JAR"

sed 's/^instance = .*/instance = vending_stub_demo/' ~/.apksim/run/org.khronos.openxr.hello_xr.opengles/launcher.conf > "$CONF"
rm -rf ~/.apksim/run/vending_stub_demo

echo "=== Installing test_app.apk + stub_vending.apk ==="
"$ENGINE" --config "$CONF" -- --install /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/test_app.apk 2>&1 | grep -E "Success|Failure"
"$ENGINE" --config "$CONF" -- --install /Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/stub_vending.apk 2>&1 | grep -E "Success|Failure"

echo "=== Running test_app WITH ShimMain (--set classpath + --main) ==="
"$ENGINE" --config "$CONF" \
  --set "classpath=${SHIM_JAR}:${ORIG_JAR}" \
  --main com.meushim.ShimMain \
  -- --run=com.example.vendingcheck --headless --exit-after-launch --timeout=15 2>&1 | grep -E "VENDING_SHIM|VENDING_CHECK|droidsim-pm|droidsim-services|DROIDSIM-RUN|Exception|Error|FATAL" | head -n 60

echo "=== Original droidsim-bootstrap.jar SHA-256 (AFTER) ==="
shasum -a 256 "$ORIG_JAR"
```

**Relevant log (the shim already intercepted, but fell into the 3-argument signature):**
```text
12-29 18:29:04.080 11788 349972 I VENDING_SHIM: Installed in-process IActivityManager shim for com.android.vending
12-29 18:29:04.155 11788 349972 I VENDING_CHECK: [1] getPackageInfo(com.android.vending) = FOUND versionName=41.2.22 versionCode=84122200 stubMeta=true
12-29 18:29:04.155 11788 349972 I VENDING_CHECK: [2] resolveService(InAppBillingService.BIND) = FOUND com.android.vending/com.android.vending.BillingStubService
12-29 18:29:04.155 11788 349972 I VENDING_CHECK: [3] resolveActivity(market://details) = FOUND com.android.vending/com.android.vending.MarketStubActivity
12-29 18:29:04.155 11788 349972 I VENDING_SHIM: Intercepted bindService for com.android.vending/com.android.vending.BillingStubService action=com.android.vending.billing.InAppBillingService.BIND -> returning in-process stub IBinder
12-29 18:29:04.157 11788 349972 E AndroidRuntime: Caused by: java.lang.NoSuchMethodException: android.app.LoadedApk$ServiceDispatcher$InnerConnection.connected [class android.content.ComponentName, interface android.os.IBinder, boolean]
```

### 6.4 Rebuild of `shim.jar` with 4-argument support (`IBinderSession`) and final run

**Commands executed:**
```bash
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
BASE="/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo"
rm -rf "$BASE/build/shim" "$BASE/build/shim.jar"
mkdir -p "$BASE/build/shim/classes" "$BASE/build/shim/dex"
javac -source 11 -target 11 -cp "$PLATFORM" -d "$BASE/build/shim/classes" "$BASE/shim/src/com/meushim/ShimMain.java"
"$BT/d8" --lib "$PLATFORM" --output "$BASE/build/shim/dex" $(find "$BASE/build/shim/classes" -name '*.class')
(cd "$BASE/build/shim/dex" && zip -q "$BASE/build/shim.jar" classes.dex)
echo "Rebuilt shim.jar"
```

```bash
ENGINE=~/.android/cli/packs/1.1.17205650/apksim/lib/apksim/host/bin/apksim_engine
ORIG_JAR=/Users/victorgazolli/.android/cli/packs/1.1.17205650/apksim/lib/apksim/sysroot/system/framework/droidsim-bootstrap.jar
SHIM_JAR=/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/shim.jar
CONF=/Users/victorgazolli/projects/opensource/3d_scan/apksim_stub_demo/build/launcher.conf

echo "=== Running test_app WITH ShimMain (--set classpath + --main) ==="
"$ENGINE" --config "$CONF" \
  --set "classpath=${SHIM_JAR}:${ORIG_JAR}" \
  --main com.meushim.ShimMain \
  -- --run=com.example.vendingcheck --headless --exit-after-launch --timeout=15 2>&1 | grep -E "VENDING_SHIM|VENDING_CHECK|droidsim-pm|droidsim-services|DROIDSIM-RUN|FATAL|Exception" | head -n 60

echo "=== Original droidsim-bootstrap.jar SHA-256 ==="
shasum -a 256 "$ORIG_JAR"
```

**Full logs of the final validation:**
```text
=== Running test_app WITH ShimMain (--set classpath + --main) ===
12-29 18:29:36.962 11864 350583 W PlatformAconfigPackage: android.os.flagging.AconfigStorageReadException: ERROR_CANNOT_READ_STORAGE_FILE: Fail to mmap storage
12-29 18:29:36.962 11864 350583 W PlatformAconfigPackage: android.os.flagging.AconfigStorageReadException: ERROR_CANNOT_READ_STORAGE_FILE: Fail to mmap storage
12-29 18:29:36.962 11864 350583 W PlatformAconfigPackage: android.os.flagging.AconfigStorageReadException: ERROR_CANNOT_READ_STORAGE_FILE: Fail to mmap storage
12-29 18:29:36.962 11864 350583 W PlatformAconfigPackage: android.os.flagging.AconfigStorageReadException: ERROR_CANNOT_READ_STORAGE_FILE: Fail to mmap storage
12-29 18:29:36.962 11864 350583 E FeatureFlagsImplExport: android.os.flagging.AconfigStorageReadException: ERROR_PACKAGE_NOT_FOUND: package android.xr cannot be found on the device
12-29 18:29:36.964 11864 350583 I VENDING_SHIM: Installed in-process IActivityManager shim for com.android.vending
12-29 18:29:36.970 11864 350583 I droidsim-pm: packages: [android, com.android.vending, com.example.vendingcheck] (2 parsed) in 4 ms
DROIDSIM-RUN entry component=com.example.vendingcheck/.MainActivity how=MAIN/LAUNCHER
DROIDSIM-RUN renderer=software
DROIDSIM-RUN bound pkg=com.example.vendingcheck process=com.example.vendingcheck uid=10000 myUid=10000 pid=11864 providers=0 onCreate=true bind_ms=18 total_ms=40
DROIDSIM-RUN launched component=com.example.vendingcheck/.MainActivity task=1 pkg=com.example.vendingcheck
12-29 18:29:37.008 11864 350583 I VENDING_CHECK: [1] getPackageInfo(com.android.vending) = FOUND versionName=41.2.22 versionCode=84122200 stubMeta=true
12-29 18:29:37.008 11864 350583 I VENDING_CHECK: [2] resolveService(InAppBillingService.BIND) = FOUND com.android.vending/com.android.vending.BillingStubService
12-29 18:29:37.008 11864 350583 I VENDING_CHECK: [3] resolveActivity(market://details) = FOUND com.android.vending/com.android.vending.MarketStubActivity
12-29 18:29:37.008 11864 350583 I VENDING_SHIM: Intercepted bindService for com.android.vending/com.android.vending.BillingStubService action=com.android.vending.billing.InAppBillingService.BIND -> returning in-process stub IBinder
12-29 18:29:37.008 11864 350583 I VENDING_CHECK: [4] bindService(InAppBillingService.BIND) returned true
12-29 18:29:37.019 11864 350583 I VENDING_CHECK: CHECK_DONE
DROIDSIM-RUN resumed component=com.example.vendingcheck/.MainActivity task=1 launch_ms=22
12-29 18:29:37.027 11864 350583 I VENDING_CHECK: [4] onServiceConnected: ComponentInfo{com.android.vending/com.android.vending.BillingStubService} descriptor=com.android.vending.billing.IInAppBillingService
12-29 18:29:37.027 11864 350583 I VENDING_SHIM: BillingStub.onTransact(PING) called by com.example.vendingcheck -> STUB_BILLING_OK(apiVersion=3, pkg=com.example.vendingcheck, store=41.2.22)
12-29 18:29:37.027 11864 350583 I VENDING_CHECK: [5] stub.transact(PING) ok=true reply=STUB_BILLING_OK(apiVersion=3, pkg=com.example.vendingcheck, store=41.2.22)
DROIDSIM-RUN idle component=com.example.vendingcheck/.MainActivity state=RESUMED idle_ms=54
DROIDSIM-RUN exit status=0
=== Original droidsim-bootstrap.jar SHA-256 ===
98ac0ac77cfc873a8fc506e23d68edbf01f088bf5aa44569ca371f36bb4ea463  /Users/victorgazolli/.android/cli/packs/1.1.17205650/apksim/lib/apksim/sysroot/system/framework/droidsim-bootstrap.jar
```

---

## 7. Integrity verification of `droidsim-bootstrap.jar`

| Moment | SHA-256 of `droidsim-bootstrap.jar` |
|---|---|
| Before anything | `98ac0ac77cfc873a8fc506e23d68edbf01f088bf5aa44569ca371f36bb4ea463` |
| After all runs | `98ac0ac77cfc873a8fc506e23d68edbf01f088bf5aa44569ca371f36bb4ea463` |

Result: **bit-for-bit intact**.

---

## 8. How to extend this pattern to other services

The same `ShimMain` can intercept and simulate any other ecosystem that `apksim` does not ship by default:

- **Google Play Store / Billing (`com.android.vending`)**: implement the AIDL transaction codes expected by the Billing client in `onTransact`.
- **Google Play Services (`com.google.android.gms`)**: install a stub APK of `com.google.android.gms` + intercept `bindService` actions (and, if needed, `getContentProvider` on the same `IActivityManager` proxy).
- **XR / Meta / Quest services (`com.oculus.*`, OpenXR)**: intercept `bindService` / `getContentProvider` / `resolveService` and return in-process stubs with the capability responses the app expects.
- **Signature verification (`GET_SIGNATURES` / `GET_SIGNING_CERTIFICATES`)**: if some app validates Google's real certificate in `PackageInfo`, the same pattern can wrap the `"package"` (`IPackageManager`) service in the `ServiceRegistry` and inject synthetic `signatures` / `signingInfo` before delegating to the original `PackageService`.
