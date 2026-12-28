#!/bin/bash
# Use a dedicated AVD without accounts. Does not downgrade or remove the app.
set -euo pipefail
cd "$(dirname "$0")/../.."
serial=${1:-}
[[ "$serial" =~ ^emulator-[0-9]+$ ]] || { echo "Usage: $0 emulator-PORT" >&2; exit 2; }
if [[ -z ${JAVA_HOME:-} && -d /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ]]; then
    export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
fi
if [[ -z ${ANDROID_HOME:-} && -d /opt/homebrew/share/android-commandlinetools ]]; then
    export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
fi
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
sdk=${ANDROID_HOME:?Set ANDROID_HOME}
bt=$sdk/build-tools/36.0.0
jar=$sdk/platforms/android-36/android.jar
device() { "$sdk/platform-tools/adb" -s "$serial" "$@"; }
name=$(device emu avd name | tr -d '\r' | head -1)
[[ -n "$name" && "$name" != aleria-* && $(device shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]] || exit 2
echo "AVD $name"
code=$(device shell dumpsys package com.hqgram.messenger | sed -n 's/^ *versionCode=\([0-9]*\).*/\1/p' | head -1)
if [[ -n "$code" && "$code" -gt 74599 ]]; then
    echo "Use a separate AVD with versionCode <= 74599 or without HQGram." >&2
    exit 2
fi
./gradlew -I gradle/hqgram.init.gradle --no-parallel --max-workers=8 -Pandroid.builder.sdkDownload=false \
    -PhqVersionCode=74599 --offline :TMessagesProj_App:assembleAfatRelease
apk=TMessagesProj_App/build/outputs/apk/afat/release/HQGram.apk
"$bt/aapt" dump badging "$apk" | grep "package: name='com.hqgram.messenger' versionCode='74599'"
app=TMessagesProj/build/intermediates/javac/release/compileReleaseJavaWithJavac/classes
work=$(mktemp -d TMessagesProj/build/ayu-update.XXXXXX)
trap 'rm -rf "$work"' EXIT
mkdir "$work"/{classes,dex}
"$JAVA_HOME/bin/javac" -cp "$jar:$app" -d "$work/classes" Tools/ayu-update-test/CheckRelease.java
"$bt/d8" --min-api 26 --lib "$jar" --classpath "$app" --output "$work/dex" \
    "$work"/classes/com/radolyn/ayugram/updates/*.class
"$bt/aapt2" link -I "$jar" --manifest Tools/ayu-update-test/AndroidManifest.xml -o "$work/probe.apk"
(cd "$work/dex" && zip -q ../probe.apk classes.dex)
python3 - "$bt/apksigner" "$work/probe.apk" <<'PY'
from pathlib import Path
import subprocess, sys
password = next(line.split('=', 1)[1] for line in Path('local.properties').read_text().splitlines() if line.startswith('HQGRAM_STORE_PASSWORD='))
subprocess.run(['nice', '-n', '10', sys.argv[1], 'sign', '--ks', '../keys/hqgram.p12', '--ks-pass', 'stdin', sys.argv[2]],
               input=(password + '\n').encode(), check=True, stdout=subprocess.DEVNULL)
PY
device install -r "$apk"
device install -r "$work/probe.apk"
trap 'device uninstall com.hqgram.updatecheck >/dev/null || true; rm -rf "$work"' EXIT
device shell am instrument -w com.hqgram.updatecheck/com.radolyn.ayugram.updates.CheckRelease | tee "$work/output"
grep -q '^INSTRUMENTATION_RESULT: release=' "$work/output"
