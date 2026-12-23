#!/bin/bash
# Walks through the camera screen on an emulator. Fails when the app stops or no photo is saved.
app=app.geostamp.camera.beta
mkdir -p screens
adb install -g app/build/outputs/apk/release/app-release.apk
adb shell cmd location set-location-enabled true
adb emu geo fix 75.1487 33.7311
shot() { adb exec-out screencap -p > "screens/$1.png"; }
tap() { # by the words on the button
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  at=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
  if [ -z "$at" ]; then echo "NOT FOUND: $1"; return 1; fi
  set -- $at; adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 3
}
photos() { adb shell ls /sdcard/Pictures/GeoStamp 2> /dev/null | grep -c jpg; }
snap() { # name, seconds: take a photo and check that one more is there
  before=$(photos); tap "Take photo"; sleep "$2"; after=$(photos); shot "$1"
  if [ "$after" -gt "$before" ]; then echo "ok $1"; else echo "NO PHOTO: $1"; bad=1; fi
}
bad=0
adb shell settings put secure immersive_mode_confirmations confirmed # no "Viewing full screen" hint over the buttons
adb logcat -c
adb shell am start -W -n $app/app.geostamp.camera.MainActivity; sleep 20
shot 01-start
snap 02-photo 8
tap "2×" || adb shell cat /sdcard/ui.xml | tr ">" "\n" | grep -oE 'text="[^"]+"' | tr "\n" " "; shot 03-zoom
adb shell input tap 540 900; sleep 1; shot 04-focus
tap "Night"; shot 05-night; snap 06-night-photo 45
tap "HDR"; snap 07-hdr-photo 45
tap "Pro"; shot 08-pro
tap "Video"; shot 09-video; tap "Start recording"; sleep 15; shot 10-recording; tap "Stop recording"; sleep 3
adb shell ls /sdcard/Movies/GeoStamp | grep -q mp4 && echo "ok video" || { echo "NO VIDEO"; bad=1; }
tap "Photo"
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1
tap "Turn screen: auto, landscape or portrait"; sleep 5; shot 11-landscape; snap 12-landscape-photo 8
tap "Night"; shot 13-landscape-night
tap "Turn screen: auto, landscape or portrait"; sleep 5; shot 14-upright-again; snap 15-upright-photo 45
adb shell pidof $app > /dev/null || { echo "APP NOT RUNNING"; bad=1; }
adb logcat -d > screens/log.txt
grep -E "FATAL EXCEPTION|E GeoStamp|W GeoStamp" -A12 screens/log.txt | head -120
grep -q "FATAL EXCEPTION" screens/log.txt && bad=1
mkdir -p screens/photos; adb pull /sdcard/Pictures/GeoStamp screens/photos > /dev/null
exit $bad
