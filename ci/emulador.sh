#!/bin/bash
set -e
cd android
gradle :app:connectedDebugAndroidTest --no-daemon
cd ..
adb pull /sdcard/Movies/Stories saida
python3 ci/conferir.py android/app/src/androidTest/assets saida
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -W -n br.fatia.stories/.MainActivity
sleep 12
adb exec-out screencap -p > tela.png
ffmpeg -v error -y -i tela.png -vf scale=360:-1 -q:v 5 tela.jpg
echo "TELA64 $(base64 -w0 tela.jpg)"
adb logcat -d -s AndroidRuntime:E chromium:I | tail -30
adb shell pidof br.fatia.stories
