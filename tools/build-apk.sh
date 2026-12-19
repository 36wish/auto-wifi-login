#!/usr/bin/env bash
# Builds the APK without Android Studio or the Google SDK, using Ubuntu's Android tools:
#   sudo apt install aapt dalvik-exchange zipalign apksigner openjdk-17-jdk
# The API 34 framework jar comes from Robolectric's "android-all" on Maven Central.
# Usage: tools/build-apk.sh   ->  build/WiFiAutologin.apk
# A test build that installs beside the app (for the Chip lab):
#   TARGET_SDK=36 APP_ID=com.captiveautologin.sdk36 APP_LABEL="WiFi Autologin SDK 36 test" tools/build-apk.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/app/src/main"
OUT="${OUT_DIR:-/tmp/cpa-build}"
PKG=com.captiveautologin
VERSION_CODE=${VERSION_CODE:-126}
VERSION_NAME=${VERSION_NAME:-1.25}
CACHE="${CACHE_DIR:-$HOME/.cache/cpa}"
JAR_URL=https://repo.maven.apache.org/maven2/org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar
ANDROID_JAR="$CACHE/android-all-34.jar"
# The signing key is kept OUT of the repo. Point KEYSTORE at it (default: a folder next to the repo).
KEYSTORE="${KEYSTORE:-$ROOT/../wifi-autologin-signing/signing.keystore}"
KS_PASS="${KS_PASS:-android}"
# Only the manifest says which API level the app targets; the code still compiles against API 34.
TARGET_SDK="${TARGET_SDK:-34}"
APP_ID="${APP_ID:-$PKG}"
APP_LABEL="${APP_LABEL:-}"

mkdir -p "$CACHE"
[ -f "$ANDROID_JAR" ] || curl -fSL -o "$ANDROID_JAR" "$JAR_URL"

rm -rf "$OUT"; mkdir -p "$OUT/gen" "$OUT/classes"
# AGP projects keep the package out of the manifest; aapt needs it.
sed "s|<manifest |<manifest package=\"$PKG\" android:versionCode=\"$VERSION_CODE\" android:versionName=\"$VERSION_NAME\" |" \
    "$SRC/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
RENAME=()
if [ "$APP_ID" != "$PKG" ]; then
  # Another package name, so it installs beside the app. Code and R stay in com.captiveautologin.
  RENAME=(--rename-manifest-package "$APP_ID")
  if [ -n "$APP_LABEL" ]; then
    sed -i "0,/android:label=\"@string\/app_name\"/s//android:label=\"$APP_LABEL\"/" "$OUT/AndroidManifest.xml"
  fi
fi

aapt package -f -m -J "$OUT/gen" -M "$OUT/AndroidManifest.xml" -S "$SRC/res" -A "$SRC/assets" \
    -I "$ANDROID_JAR" --min-sdk-version 26 --target-sdk-version "$TARGET_SDK" ${RENAME[@]+"${RENAME[@]}"} \
    -F "$OUT/app.unaligned.apk"

find "$SRC/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -nowarn -Xlint:-options --release 8 -encoding UTF-8 -classpath "$ANDROID_JAR" \
    -d "$OUT/classes" @"$OUT/sources.txt"

dalvik-exchange --dex --min-sdk-version=26 --output="$OUT/classes.dex" "$OUT/classes"
(cd "$OUT" && aapt add -k app.unaligned.apk classes.dex >/dev/null)
zipalign -f -p 4 "$OUT/app.unaligned.apk" "$OUT/app.aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
  if [ "${NEW_KEY:-}" = "1" ]; then
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias app \
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=WiFi Autologin" >/dev/null
    echo "Made a NEW signing key at $KEYSTORE. Phones with an older build must uninstall first."
  else
    echo "Signing key not found at $KEYSTORE." >&2
    echo "Set KEYSTORE=/path/to/signing.keystore, or NEW_KEY=1 to make a new one (breaks updates)." >&2
    exit 1
  fi
fi
apksigner sign --ks "$KEYSTORE" --ks-pass pass:"$KS_PASS" --key-pass pass:"$KS_PASS" --ks-key-alias app \
    --out "$OUT/WiFiAutologin.apk" "$OUT/app.aligned.apk"
apksigner verify "$OUT/WiFiAutologin.apk"
echo "Built $OUT/WiFiAutologin.apk"
