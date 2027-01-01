#!/usr/bin/env bash
# Tries the finished APK on an Android emulator (GitHub runs this after every build): does it open, does a timer set by
# typing ring with the app in the background, does it survive a restart of the app? Pictures go to the folder in $2.
set -euo pipefail
apk="$1"; out="$2"; app=io.github.joel2312code.joel; mkdir -p "$out"
shot() { adb exec-out screencap -p > "$out/$1.png"; }
adb logcat -c
adb install -g "$apk"
adb shell am start -W -n "$app/.MainActivity"; sleep 12; shot 1-first-start
tap() { adb shell input tap "$1" "$2"; sleep 3; }   # places on a Pixel 6 screen (1080 x 2400); the page never stands still, so Android can't look words up
tap 540 1777; shot 2-home
tap 400 2226; for part in timer%s 40%s seconds; do adb shell input text "$part"; sleep 4; done; shot 3-typing; adb shell input keyevent 66; sleep 4; shot 3-timer
adb shell dumpsys alarm | grep -q "$app" || { echo "no alarm was set"; exit 1; }
tap 916 202; shot 4-menu; tap 250 404; shot 5-today
adb shell input keyevent 3; sleep 40
adb shell dumpsys notification --noredact | grep -q "Time's up" && echo "ok: the timer rang in the background" || { echo "the timer didn't ring"; shot no-ring; exit 1; }
adb shell cmd statusbar expand-notifications; sleep 3; shot 6-notification; adb shell cmd statusbar collapse
if adb root >/dev/null 2>&1; then sleep 4; adb wait-for-device; adb shell am start -n "$app/.WidgetConfigActivity" --ei appWidgetId 1; sleep 5; shot 7-widget; fi
adb shell am force-stop "$app"; adb shell am start -W -n "$app/.MainActivity"; sleep 8; shot 8-again
# ask the (pretend) PC something, leave the app before it answers: the answer has to come as a notification
python3 "$(dirname "$0")/pretend_pc.py" > /dev/null 2>&1 & pc=$!; trap 'kill $pc' EXIT
adb shell am start -a android.intent.action.VIEW -d "'joel://10.0.2.2:8765/?code=test'" "$app"; sleep 5; shot 9-connect
adb shell input keyevent 61; adb shell input keyevent 61; adb shell input keyevent 66; sleep 6; shot 10-connected
tap 130 202; shot 11-home; tap 400 2226; adb shell input text "report"; sleep 4; adb shell input keyevent 66; sleep 2; shot 12-asked
adb shell input keyevent 3; sleep 4
adb shell dumpsys activity services "$app" | grep -q "isForeground=true" && echo "ok: keeps working in the background" || { echo "nothing keeps it awake"; exit 1; }
sleep 16; adb shell dumpsys notification --noredact | grep -q "Your report is ready" && echo "ok: the answer came as a notification" || { echo "no notification for the answer"; shot no-answer; adb logcat -d | grep -iE "joel|ForegroundService" | tail -40; exit 1; }
adb shell dumpsys activity services "$app" | grep -q "isForeground=true" && { echo "the service didn't stop"; exit 1; } || echo "ok: and then it rests"
adb shell cmd statusbar expand-notifications; sleep 3; shot 13-answer; adb shell cmd statusbar collapse
adb logcat -d > "$out/log.txt"
if grep -A 12 "FATAL EXCEPTION" "$out/log.txt" | grep -q "$app"; then grep -A 30 "FATAL EXCEPTION" "$out/log.txt" | head -60; exit 1; fi
grep -E "chromium.*(CONSOLE|ERROR)" "$out/log.txt" | head -20 || true
echo "ok: no crashes"
