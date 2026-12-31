#!/usr/bin/env bash
# Manual APK build without Gradle.
#
# Why: in this sandbox, Gradle's HTTP client cannot download plugins
# through the egress proxy (connection reset), while curl can. So the
# toolchain pieces (JDK, SDK platform/build-tools, Kotlin compiler,
# AndroidX Webkit AAR) were fetched with curl into ~/workspace/android-env
# and this script drives aapt2 + kotlinc + d8 + zipalign + apksigner
# directly. The Gradle project files remain for a normal machine build.
set -e
cd "$(dirname "$0")"
ENV="$HOME/workspace/android-env"
export JAVA_HOME="$ENV/jdk"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$ENV/sdk"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
OUT="app/build/manual"
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/dex"

# AndroidX Webkit + Core classes from their AARs (fetched via curl).
mkdir -p "$OUT/aar-webkit" "$OUT/aar-core"
unzip -q -o "$ENV/dl/webkit.aar" -d "$OUT/aar-webkit"
unzip -q -o "$ENV/dl/core.aar" -d "$OUT/aar-core"
WEBKIT_JAR="$OUT/aar-webkit/classes.jar"
CORE_JAR="$OUT/aar-core/classes.jar"

# Resources + manifest -> unsigned APK skeleton (also generates R.java).
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
# aapt2 needs the package attribute that AGP would inject from namespace.
sed 's|<manifest |<manifest package="com.multimuse.app" |' \
  app/src/main/AndroidManifest.xml > "$OUT/AndroidManifest.xml"
"$BT/aapt2" link \
  -o "$OUT/app-unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$OUT/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code 4 \
  --version-name 1.0.3 \
  "$OUT/res.zip"

# Kotlin sources -> classes.jar
"$ENV/kotlinc/bin/kotlinc" \
  -cp "$ANDROID_JAR:$WEBKIT_JAR:$CORE_JAR" \
  -jvm-target 17 \
  -d "$OUT/classes.jar" \
  app/src/main/java/com/multimuse/app/MainActivity.kt \
  app/src/main/java/com/multimuse/app/QuotaBridge.kt \
  app/src/main/java/com/multimuse/app/UpdateChecker.kt \
  "$OUT/gen/com/multimuse/app/R.java"

# Dex everything (app + kotlin-stdlib + AndroidX classes).
"$BT/d8" \
  --lib "$ANDROID_JAR" \
  --min-api 26 \
  --output "$OUT/dex" \
  "$OUT/classes.jar" \
  "$ENV/kotlinc/lib/kotlin-stdlib.jar" \
  "$WEBKIT_JAR" \
  "$CORE_JAR"

# Add classes.dex, align, sign with a debug key (kept in android-env so
# future overwrite installs keep the same signature and login data).
cp "$OUT/app-unsigned.apk" "$OUT/app-with-dex.apk"
(cd "$OUT/dex" && zip -q ../app-with-dex.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/app-with-dex.apk" "$OUT/app-aligned.apk"

KEYSTORE="$ENV/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=MultiMuse,C=CN" >/dev/null 2>&1
fi
mkdir -p app/build/outputs/apk/debug
"$BT/apksigner" sign \
  --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out app/build/outputs/apk/debug/MultiMuse-1.0.3.apk \
  "$OUT/app-aligned.apk"
"$BT/apksigner" verify --print-certs app/build/outputs/apk/debug/MultiMuse-1.0.3.apk | head -3
ls -lh app/build/outputs/apk/debug/MultiMuse-1.0.3.apk
