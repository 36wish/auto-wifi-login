#!/usr/bin/env bash
# Renders every screen off-device with Robolectric and writes PNGs to tools/ui-preview/shots.
# Needs Maven and a finished build from tools/build-apk.sh (OUT_DIR defaults to /tmp/cpa-build).
# androidx.test lives on Google's Maven, which isn't always reachable, so tiny stand-ins are compiled here.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
OUT_DIR="${OUT_DIR:-/tmp/cpa-build}"
ANDROID_JAR="${ANDROID_JAR:-$HOME/.cache/cpa/android-all-34.jar}"
mkdir -p "$HERE/build/stubs" "$HERE/src/test/resources/com/android/tools"
javac --release 17 -cp "$ANDROID_JAR" -d "$HERE/build/stubs" $(find "$HERE/androidx-stubs" -name '*.java')
(cd "$HERE/build/stubs" && jar cf "$HERE/build/axstub.jar" .)
(cd "$OUT_DIR/classes" && jar cf "$HERE/build/app-classes.jar" .)
cat > "$HERE/src/test/resources/com/android/tools/test_config.properties" <<P
android_merged_manifest=$OUT_DIR/AndroidManifest.xml
android_merged_assets=$ROOT/app/src/main/assets
android_resource_apk=$OUT_DIR/app.aligned.apk
android_custom_package=com.captiveautologin
P
# Robolectric looks up the newest framework jar for resources; point it at the API 34 one.
D="$(mvn -q help:evaluate -Dexpression=settings.localRepository -DforceStdout 2>/dev/null)/org/robolectric/android-all-instrumented/14-robolectric-10818077-i7"
(cd "$HERE" && mvn -q -B dependency:resolve >/dev/null)
[ -e "$D/android-all-instrumented-15-robolectric-12650502-i7.jar" ] || ln -s android-all-instrumented-14-robolectric-10818077-i7.jar "$D/android-all-instrumented-15-robolectric-12650502-i7.jar"
(cd "$HERE" && mvn -q -B test -Dshots.dir="$HERE/shots")
echo "Screens written to $HERE/shots"
