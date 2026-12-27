#!/usr/bin/env bash
# Build a test-only instrumentation APK for the locally signed test app.
set -eu
cd "$(dirname "$0")/.."
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
BT="$SDK/build-tools/35.0.0"
API="$SDK/platforms/android-35/android.jar"
OUT="$PWD/build/check"
mkdir -p "$OUT"/{classes,app,dex,gen}
if [ ! -f verify/assets/test.mp4 ];then bash verify/fixture.sh;fi
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
sed 's/<manifest /<manifest package="cn.qingjian.studio" /' app/src/main/AndroidManifest.xml > "$OUT/AndroidManifest.xml"
"$BT/aapt2" link -I "$API" --manifest "$OUT/AndroidManifest.xml" --java "$OUT/gen" -o "$OUT/stubs.apk" "$OUT/res.zip"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$API:$BT/core-lambda-stubs.jar" -d "$OUT/app" $(find app/src/main/java "$OUT/gen" -name '*.java')
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$API:$BT/core-lambda-stubs.jar" -cp "$OUT/app" -d "$OUT/classes" verify/Probe.java
jar cf "$OUT/test.jar" -C "$OUT/classes" .
"$BT/d8" --release --lib "$API" --classpath "$OUT/app" --min-api 29 --output "$OUT/dex" "$OUT/test.jar"
"$BT/aapt2" link -I "$API" -A verify/assets --manifest verify/AndroidManifest.xml -o "$OUT/test.apk" --min-sdk-version 29 --target-sdk-version 35
(cd "$OUT/dex";zip -q "$OUT/test.apk" classes.dex)
"$BT/zipalign" -f 4 "$OUT/test.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$PWD/build/sdk-local/local-debug.p12" --ks-pass pass:android --out "$OUT/probe.apk" "$OUT/aligned.apk"
