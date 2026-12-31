#!/usr/bin/env bash
# Feeds badly formed hotspot replies through the app's own HTTP client and checks it copes.
# Run tools/build-apk.sh first (it leaves the compiled classes and android.jar behind).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
classes="${OUT_DIR:-/tmp/cpa-build}/classes"
jar="${ANDROID_JAR:-$HOME/.cache/cpa/android-all-34.jar}"
out="$(mktemp -d)"
javac -nowarn -cp "$classes:$jar" -d "$out" "$here"/src/com/captiveautologin/*.java
java -cp "$out:$classes:$jar" com.captiveautologin.DecTest
java -cp "$out:$classes:$jar" com.captiveautologin.NetTest
java -cp "$out:$classes:$jar" com.captiveautologin.UpdaterTest
# Set FAILURES_DIR to a folder of unzipped failure reports to also check real ones (never committed).
java -cp "$out:$classes:$jar" com.captiveautologin.ReportCleanerTest
rm -rf "$out"
