#!/bin/bash
# Signed release instrumentation, local emulator only. Run after assembling HQGram.
set -euo pipefail
cd "$(dirname "$0")/../.."
serial=${1:-}
[[ "$serial" =~ ^emulator-[0-9]+$ ]] || { echo "Usage: $0 emulator-PORT" >&2; exit 2; }
sdk=${ANDROID_HOME:?Set ANDROID_HOME}
bt=$sdk/build-tools/36.0.0
jar=$sdk/platforms/android-36/android.jar
adb=$sdk/platform-tools/adb
[[ $("$adb" -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
"$adb" -s "$serial" emu avd name
"$adb" -s "$serial" shell dumpsys package com.hqgram.messenger | grep versionCode
app=TMessagesProj/build/intermediates/javac/release/compileReleaseJavaWithJavac/classes
tests=TMessagesProj/src/androidTest/java/com/radolyn/ayugram/database
room=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/9.9.2/transforms" \( -name 'room-runtime-2.6.1-api.jar' -o -name 'sqlite-2.4.0-api.jar' \) | paste -sd: -)
work=$(mktemp -d TMessagesProj/build/ayu-test.XXXXXX)
trap 'rm -rf "$work"' EXIT
mkdir "$work"/{classes,dex,assets}
cp TMessagesProj/schemas/com.radolyn.ayugram.database.AyuDatabase/1.json "$work/assets/"
nice -n 10 "$JAVA_HOME/bin/javac" -cp "$jar:$app:$room" -d "$work/classes" Tools/ayu-archive-test/Check.java "$tests"/Ayu{OwnershipMigration,MediaBurst}Test.java
nice -n 10 "$bt/d8" --min-api 26 --lib "$jar" --output "$work/dex" --classpath "$app" "$work/classes/com/hqgram/bench/Check.class" "$work"/classes/com/radolyn/ayugram/database/*.class
nice -n 10 "$bt/aapt2" link -A "$work/assets" -I "$jar" --manifest Tools/ayu-archive-test/AndroidManifest.xml -o "$work/probe.apk"
(cd "$work/dex" && zip -q ../probe.apk classes.dex)
python3 - "$bt/apksigner" "$work/probe.apk" <<'PY'
from pathlib import Path
import subprocess, sys
password = next(line.split('=', 1)[1] for line in Path('local.properties').read_text().splitlines() if line.startswith('HQGRAM_STORE_PASSWORD='))
subprocess.run(['nice', '-n', '10', sys.argv[1], 'sign', '--ks', '../keys/hqgram.p12', '--ks-pass', 'stdin', sys.argv[2]],
               input=(password + '\n').encode(), check=True, stdout=subprocess.DEVNULL)
PY
"$adb" -s "$serial" install -r "$work/probe.apk"
trap '"$adb" -s "$serial" uninstall com.hqgram.bench >/dev/null || true; rm -rf "$work"' EXIT
# Optional empty secondary users, one for each offline cold start. Never write fixtures to user 0.
if [[ -n ${2:-} && -n ${3:-} ]]; then
    for slots in 1 16; do
        user=$2
        if [[ $slots == 16 ]]; then user=$3; fi
        [[ "$user" =~ ^[1-9][0-9]*$ ]]
        "$adb" -s "$serial" shell cmd package install-existing --user "$user" com.hqgram.bench
        "$adb" -s "$serial" shell am instrument --user "$user" -w -e prepare yes -e slots "$slots" com.hqgram.bench/.Check | tee "$work/prep-$slots"
        grep -q "INSTRUMENTATION_RESULT: prepared=$slots" "$work/prep-$slots"
        "$adb" -s "$serial" shell am instrument --user "$user" -w -e slots "$slots" com.hqgram.bench/.Check | tee "$work/slots-$slots"
        grep -q "INSTRUMENTATION_RESULT: slots=active=$slots " "$work/slots-$slots"
        if [[ $slots == 16 ]]; then
            grep -q 'INSTRUMENTATION_RESULT: backup=.*passed' "$work/slots-$slots"
            grep -q 'INSTRUMENTATION_RESULT: stress=20000 rows' "$work/slots-$slots"
        fi
    done
fi
"$adb" -s "$serial" shell am instrument -w com.hqgram.bench/.Check | tee "$work/output"
grep -q 'INSTRUMENTATION_RESULT: migration=.*passed' "$work/output"
grep -q 'INSTRUMENTATION_RESULT: burst=5000 files verified' "$work/output"
