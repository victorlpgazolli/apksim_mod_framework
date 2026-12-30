#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/36.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
KOTLIN_STDLIB="/opt/homebrew/opt/kotlin/libexec/lib/kotlin-stdlib.jar"
BUILD_DIR="$ROOT_DIR/build"
KEYSTORE="$BUILD_DIR/debug.keystore"

for tool in kotlinc python3 keytool zip; do
    command -v "$tool" >/dev/null 2>&1 || { echo "Missing tool: $tool" >&2; exit 1; }
done
for tool in "$BT/d8" "$BT/aapt2" "$BT/zipalign" "$BT/apksigner"; do
    [[ -x "$tool" ]] || { echo "Missing Android build-tool: $tool" >&2; exit 1; }
done
[[ -f "$PLATFORM" ]] || { echo "Missing platform jar: $PLATFORM" >&2; exit 1; }
[[ -f "$KOTLIN_STDLIB" ]] || { echo "Missing kotlin-stdlib.jar: $KOTLIN_STDLIB" >&2; exit 1; }

echo "==> 1. Cleaning build directory"
rm -rf "$BUILD_DIR"
mkdir -p \
    "$BUILD_DIR/shim-core/classes" \
    "$BUILD_DIR/shim-core/dex" \
    "$BUILD_DIR/stubs/classes" \
    "$BUILD_DIR/stubs/dex" \
    "$BUILD_DIR/stubs-res/META-INF" \
    "$BUILD_DIR/stub-manifests" \
    "$BUILD_DIR/stub-apks" \
    "$BUILD_DIR/test_app/classes" \
    "$BUILD_DIR/test_app/dex"

echo "==> 2. Generating debug keystore"
keytool -genkeypair \
    -v \
    -keystore "$KEYSTORE" \
    -storepass android \
    -alias androiddebugkey \
    -keypass android \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1

echo "==> 3. Compiling shim-core"
SHIM_CORE_SRC=()
while IFS= read -r f; do SHIM_CORE_SRC+=("$f"); done < <(find "$ROOT_DIR/shim-core/src" -name '*.kt' | sort)
if [[ ${#SHIM_CORE_SRC[@]} -eq 0 ]]; then
    echo "No Kotlin sources found in shim-core/src" >&2
    exit 1
fi
kotlinc -jvm-target 11 -cp "$PLATFORM" -d "$BUILD_DIR/shim-core/classes" "${SHIM_CORE_SRC[@]}"

echo "==> 4. Dexing shim-core into build/shim-core.jar"
SHIM_CORE_CLASSES=()
while IFS= read -r f; do SHIM_CORE_CLASSES+=("$f"); done < <(find "$BUILD_DIR/shim-core/classes" -name '*.class' | sort)
"$BT/d8" --lib "$PLATFORM" --output "$BUILD_DIR/shim-core/dex" "${SHIM_CORE_CLASSES[@]}" "$KOTLIN_STDLIB"
(cd "$BUILD_DIR/shim-core/dex" && zip -q -r "$BUILD_DIR/shim-core.jar" classes.dex)

echo "==> 5. Generating stub index and manifests"
python3 "$ROOT_DIR/scripts/generate_index.py" \
    "$ROOT_DIR/stubs" \
    "$ROOT_DIR/system" \
    "$BUILD_DIR/stubs-res/META-INF/apksim-stubs.json" \
    "$BUILD_DIR/stub-manifests"

echo "==> 6. Compiling stubs and system hooks"
STUB_SRC=()
if [[ -d "$ROOT_DIR/stubs" ]]; then
    while IFS= read -r f; do STUB_SRC+=("$f"); done < <(find "$ROOT_DIR/stubs" -name '*.kt' | sort)
fi
if [[ -d "$ROOT_DIR/system" ]]; then
    while IFS= read -r f; do STUB_SRC+=("$f"); done < <(find "$ROOT_DIR/system" -name '*.kt' | sort)
fi
if [[ ${#STUB_SRC[@]} -eq 0 ]]; then
    echo "No Kotlin sources found in stubs/ or system/" >&2
    exit 1
fi
kotlinc -jvm-target 11 -cp "$PLATFORM:$BUILD_DIR/shim-core/classes" -d "$BUILD_DIR/stubs/classes" "${STUB_SRC[@]}"

echo "==> 7. Dexing stubs"
STUB_CLASSES=()
while IFS= read -r f; do STUB_CLASSES+=("$f"); done < <(find "$BUILD_DIR/stubs/classes" -name '*.class' | sort)
"$BT/d8" --lib "$PLATFORM" --output "$BUILD_DIR/stubs/dex" "${STUB_CLASSES[@]}"

echo "==> 7b. Packaging okhttp-shadow.jar (okhttp3 pin bypass for boot_classpath)"
mkdir -p "$BUILD_DIR/okhttp-shadow/dex"
OKHTTP_CLASSES=()
while IFS= read -r f; do OKHTTP_CLASSES+=("$f"); done < <(find "$BUILD_DIR/stubs/classes/okhttp3" -name '*.class' 2>/dev/null | sort)
if [[ ${#OKHTTP_CLASSES[@]} -gt 0 ]]; then
    "$BT/d8" --lib "$PLATFORM" --output "$BUILD_DIR/okhttp-shadow/dex" "${OKHTTP_CLASSES[@]}"
    (
        cd "$BUILD_DIR/okhttp-shadow/dex"
        zip -q "$BUILD_DIR/okhttp-shadow.jar" classes.dex
    )
    echo "    - $BUILD_DIR/okhttp-shadow.jar (${#OKHTTP_CLASSES[@]} classes)"
else
    echo "    - no okhttp3 classes found (skipping)"
fi

echo "==> 8. Packaging build/stubs.jar and build/apksim-stubs.json"
cp "$BUILD_DIR/stubs-res/META-INF/apksim-stubs.json" "$BUILD_DIR/apksim-stubs.json"
(
    cd "$BUILD_DIR/stubs/dex"
    zip -q "$BUILD_DIR/stubs.jar" classes.dex
)
(
    cd "$BUILD_DIR/stubs-res"
    zip -q -u "$BUILD_DIR/stubs.jar" META-INF/apksim-stubs.json
)

echo "==> 9. Building stub APKs"
if [[ -s "$BUILD_DIR/stub-manifests/packages.txt" ]]; then
    while IFS= read -r pkg; do
        [[ -z "$pkg" ]] && continue
        manifest="$BUILD_DIR/stub-manifests/$pkg/AndroidManifest.xml"
        unsigned="$BUILD_DIR/stub-apks/${pkg}.unsigned.apk"
        aligned="$BUILD_DIR/stub-apks/${pkg}.aligned.apk"
        signed="$BUILD_DIR/stub-apks/${pkg}.apk"

        echo "    - $pkg"
        "$BT/aapt2" link -I "$PLATFORM" --manifest "$manifest" -o "$unsigned"
        "$BT/zipalign" -f 4 "$unsigned" "$aligned"
        "$BT/apksigner" sign \
            --ks "$KEYSTORE" \
            --ks-pass pass:android \
            --key-pass pass:android \
            --ks-key-alias androiddebugkey \
            --out "$signed" \
            "$aligned"
        rm -f "$unsigned" "$aligned" "$signed.idsig"
    done < "$BUILD_DIR/stub-manifests/packages.txt"
fi

echo "==> 10. Building test_app.apk"
TEST_SRC=()
while IFS= read -r f; do TEST_SRC+=("$f"); done < <(find "$ROOT_DIR/test_app/src" -name '*.kt' | sort)
kotlinc -jvm-target 11 -cp "$PLATFORM" -d "$BUILD_DIR/test_app/classes" "${TEST_SRC[@]}"
TEST_CLASSES=()
while IFS= read -r f; do TEST_CLASSES+=("$f"); done < <(find "$BUILD_DIR/test_app/classes" -name '*.class' | sort)
"$BT/d8" --lib "$PLATFORM" --output "$BUILD_DIR/test_app/dex" "${TEST_CLASSES[@]}" "$KOTLIN_STDLIB"

TEST_UNSIGNED="$BUILD_DIR/test_app/unsigned.apk"
TEST_ALIGNED="$BUILD_DIR/test_app/aligned.apk"
"$BT/aapt2" link -I "$PLATFORM" --manifest "$ROOT_DIR/test_app/AndroidManifest.xml" -o "$TEST_UNSIGNED"
(cd "$BUILD_DIR/test_app/dex" && zip -q -u "$TEST_UNSIGNED" classes.dex)
"$BT/zipalign" -f 4 "$TEST_UNSIGNED" "$TEST_ALIGNED"
"$BT/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    --out "$BUILD_DIR/test_app.apk" \
    "$TEST_ALIGNED"
rm -f "$BUILD_DIR/test_app.apk.idsig"

echo "==> Build complete:"
echo "    - $BUILD_DIR/shim-core.jar"
echo "    - $BUILD_DIR/stubs.jar"
echo "    - $BUILD_DIR/okhttp-shadow.jar"
echo "    - $BUILD_DIR/apksim-stubs.json"
echo "    - $BUILD_DIR/stub-apks/"
echo "    - $BUILD_DIR/test_app.apk"
