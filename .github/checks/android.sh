#!/bin/bash
# android.sh <new unsigned apk> <previous apk> <folder for the logs>: the new version is installed over the
# previous one in an emulator without a network. Both get the same throwaway signature here, the real one
# is compared by the owner before a release.
set -uo pipefail
new=$1 old=$2 out=$3; work=$(mktemp -d); mkdir -p "$out"; app=com.hqgram.messenger
export JAVA_HOME="$JAVA_HOME_17_X64" ANDROID_AVD_HOME=$work/avds; export PATH=$JAVA_HOME/bin:$PATH
tools=$ANDROID_HOME/build-tools/36.0.0; adb="$ANDROID_HOME/platform-tools/adb -s emulator-5592"
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n check -k 'system-images;android-36;google_apis;x86_64' > /dev/null || exit 1
config=$(find "$ANDROID_AVD_HOME" -name config.ini)
grep -vE '^hw\.(ramSize|lcd\.(width|height|density)|keyboard)=|^disk.dataPartition.size' "$config" > "$work/config"
printf 'hw.ramSize=4096\nhw.lcd.width=1080\nhw.lcd.height=2400\nhw.lcd.density=420\nhw.keyboard=no\ndisk.dataPartition.size=6G\n' >> "$work/config"; cp "$work/config" "$config"
"$ANDROID_HOME/emulator/emulator" -avd check -port 5592 -gpu swiftshader_indirect -no-window -no-audio -no-boot-anim -no-snapshot -cores 4 -memory 4096 \
  -camera-back none -camera-front none > "$out/emulator.log" 2>&1 &
trap '$adb emu kill > /dev/null 2>&1; rm -rf "$work"' EXIT
keytool -genkeypair -keystore "$work/k.jks" -storepass android -keypass android -alias k -keyalg RSA -dname CN=test -validity 99 2> /dev/null
for name in old new; do
  "$tools/apksigner" sign --ks "$work/k.jks" --ks-pass pass:android --out "$work/$name.apk" "${!name}" || exit 1
done
for i in $(seq 1 240); do [ "$($adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
$adb shell getprop ro.product.cpu.abilist
$adb shell svc wifi disable; $adb shell cmd connectivity airplane-mode enable; $adb shell locksettings set-disabled true
fact() { $adb shell dumpsys package $app | tr -d '\r' | grep -m1 -oE "$1=[^ ]+( [0-9:]+)?" | cut -d= -f2; }
alive() {
  $adb logcat -c; $adb shell am start -W -n $app/org.telegram.ui.LaunchActivity > /dev/null; sleep 40
  first=$($adb shell pidof $app); sleep 10
  $adb logcat -b crash -d > "$out/crash-$1.txt"; $adb exec-out screencap -p > "$out/$1.png"
  [ -n "$first" ] && [ "$first" = "$($adb shell pidof $app)" ] && ! grep -q $app "$out/crash-$1.txt" && echo "$1 version works" && return
  head -40 "$out/crash-$1.txt"; echo "::error::The $1 version closes"; exit 1
}
$adb install -g "$work/old.apk" | grep -q Success || { echo '::error::The previous version is not installed'; exit 1; }
alive previous; since=$(fact firstInstallTime) before=$(fact versionCode)
said=$($adb install -r "$work/new.apk" 2>&1); grep -q Success <<< "$said" || { echo "::error::The new version does not install over the previous one: $said"; exit 1; }
alive new
echo "version $before -> $(fact versionCode), installed first $since"
[ "$(fact versionCode)" -gt "$before" ] && [ "$(fact firstInstallTime)" = "$since" ] || { echo '::error::The number is not newer or the data started anew'; exit 1; }
