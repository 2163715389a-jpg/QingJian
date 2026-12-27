#!/usr/bin/env bash
# A direct Android SDK build, independent of Android Studio and Maven.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK" ]]; then echo "请设置 ANDROID_HOME 指向 Android SDK"; exit 1; fi
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
SRC=app/src/main
BASE="$PWD/build/sdk-local"
mkdir -p "$BASE"
O=$(mktemp -d "$BASE/work.XXXXXXXX")
trap 'rm -rf "$O"' EXIT
mkdir -p "$O"/{classes,gen,dex}
"$BT/aapt2" compile --dir "$SRC/res" -o "$O/res.zip"
sed 's/<manifest /<manifest package="cn.qingjian.studio" /' "$SRC/AndroidManifest.xml" > "$O/AndroidManifest.xml"
"$BT/aapt2" link -I "$PLATFORM" --manifest "$O/AndroidManifest.xml" --java "$O/gen" -o "$O/unpacked.apk" -A "$SRC/assets" --min-sdk-version 29 --target-sdk-version 35 --rename-manifest-package cn.qingjian.studio.cornerfix --version-code 6 --version-name 1.3.1 "$O/res.zip"
find "$SRC/java" "$O/gen" -name '*.java' -print0 | xargs -0 javac -encoding UTF-8 -g:source,lines -source 8 -target 8 -bootclasspath "$PLATFORM:$BT/core-lambda-stubs.jar" -d "$O/classes"
jar cf "$O/compiled.jar" -C "$O/classes" .
"$BT/d8" --release --lib "$PLATFORM" --min-api 29 --output "$O/dex" "$O/compiled.jar"
(cd "$O/dex"; zip -q "$O/unpacked.apk" classes.dex)
"$BT/zipalign" -p -f 4 "$O/unpacked.apk" "$O/aligned.apk"
# Test signing identity stays inside the local build folder. Never use for publishing.
KEYSTORE="$BASE/local-debug.p12"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -storetype PKCS12 -alias localdebug -keystore "$KEYSTORE" -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --out "$BASE/QingJian-local.apk" "$O/aligned.apk"
"$BT/apksigner" verify --verbose "$BASE/QingJian-local.apk"
echo "$BASE/QingJian-local.apk"
