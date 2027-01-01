#!/bin/sh
# Builds the gummy APK from the Blood package in the parent directory.
#
#   ./build-apk.sh [OUT_DIR]
#
# Needs: Blood 0.0.30 (~/.blood/bin), JDK 21, Android SDK with
# platforms/android-35, build-tools/35.0.0 and ndk/27.2.12479018
# (ANDROID_HOME defaults to ~/Library/Android/sdk).
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
PKG_ROOT=$(dirname "$HERE")
ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}
BT="$ANDROID_HOME/build-tools/35.0.0"
NDK="$ANDROID_HOME/ndk/27.2.12479018"
PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"
OUT=${1:-$HERE/build}

PATH="$HOME/.blood/bin:$JAVA_HOME/bin:$PATH"
export PATH
export ANDROID_NDK_HOME="$NDK"
export ANDROID_HOME

mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen" "$OUT/pkg/lib/arm64-v8a"

echo "==> Blood: build android-arm64 brain (score + agent)"
( cd "$PKG_ROOT" && blood build --target android-arm64 -o "$OUT/libblood_score.so" )
cp "$OUT/libblood_score.so" "$OUT/pkg/lib/arm64-v8a/libblood_score.so"

echo "==> aapt2: compile resources, link manifest + assets"
"$BT/aapt2" compile --dir "$HERE/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" \
    -I "$PLATFORM" \
    --manifest "$HERE/AndroidManifest.xml" \
    -A "$HERE/assets" \
    "$OUT/res.zip" \
    --java "$OUT/gen" \
    --min-sdk-version 28 --target-sdk-version 35

echo "==> javac"
"$JAVA_HOME/bin/javac" -source 8 -target 8 -Xlint:-options -bootclasspath "$PLATFORM" \
    -d "$OUT/classes" \
    $(find "$HERE/src" -name '*.java') \
    "$OUT/gen/com/kimyootak/gummy/R.java"

echo "==> d8"
"$BT/d8" --lib "$PLATFORM" --min-api 28 --output "$OUT/dex" \
    $(find "$OUT/classes" -name '*.class')

echo "==> package + align + sign"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
cp "$OUT/dex/classes.dex" "$OUT/pkg/classes.dex"
( cd "$OUT/pkg" && zip -q -r "$OUT/unsigned.apk" classes.dex lib )
"$BT/zipalign" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$OUT/debug.keystore" ]; then
    "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$OUT/debug.keystore" \
        -alias androiddebugkey -storepass android -keypass android \
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Blood Score, O=kimyootak12"
fi
"$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/gummy.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/gummy.apk"
"$BT/aapt2" dump badging "$OUT/gummy.apk" | head -5
ls -la "$OUT/gummy.apk"
