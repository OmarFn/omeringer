#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_SDK_ROOT:-$HOME/workspace/android-sdk}"
export JAVA_HOME="${JAVA_HOME:-$SDK/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
rm -rf build && mkdir -p build/compiled build/classes build/dex build/gen
"$BT/aapt2" compile --dir res -o build/compiled/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml build/compiled/res.zip --java build/gen --min-sdk-version 24 --target-sdk-version 34
javac -encoding UTF-8 -source 17 -target 17 -cp "$ANDROID_JAR" -d build/classes $(find src -name '*.java')
"$BT/d8" --lib "$ANDROID_JAR" --min-api 24 --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$HOME/workspace/omeringer-android/omeringer.keystore" --ks-pass pass:$KEYSTORE_PASS --key-pass pass:$KEYSTORE_PASS --out build/omeringer.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/omeringer.apk
"$BT/aapt2" dump badging build/omeringer.apk | head -20
mkdir -p "$HOME/workspace/your_files"
cp build/omeringer.apk "$HOME/workspace/your_files/omeringer.apk"
ls -lh "$HOME/workspace/your_files/omeringer.apk"
sha256sum "$HOME/workspace/your_files/omeringer.apk"
