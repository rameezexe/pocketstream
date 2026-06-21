#!/usr/bin/env bash
# Build the signed PocketStream release APK.
# Requires JDK 17 and the Android command-line SDK (see local.properties).
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"

./gradlew :app:assembleRelease --no-daemon

APK="app/build/outputs/apk/release/app-release.apk"
echo
echo "Built: $(cd "$(dirname "$APK")" && pwd)/$(basename "$APK")"
ls -lh "$APK"
