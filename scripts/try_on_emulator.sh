#!/usr/bin/env bash
# Tries the finished APK on an Android emulator (GitHub runs this after every build): does it open, does a timer set by
# typing ring with the app in the background, does it survive a restart of the app? Pictures go to the folder in $2.
set -euo pipefail
apk="$1"; out="$2"; app=io.github.joel2312code.joel; mkdir -p "$out"
shot() { adb exec-out screencap -p > "$out/$1.png"; }
adb logcat -c
adb install -g "$apk"
adb shell am start -W -n "$app/.MainActivity"; sleep 12; shot 1-first-start
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb shell cat /sdcard/ui.xml; }
tap() {   # tap the thing with these words on it
  local b; b=$(dump | tr '>' '\n' | grep -F "$1" | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | head -1 | grep -oE '[0-9]+' | tr '\n' ' ')
  [ -n "$b" ] || { echo "can't find '$1'"; shot "missing"; dump | head -c 6000; exit 1; }
  set -- $b; adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 3; }
tap "Look around first"; shot 2-home
tap "Ask JOEL anything"; adb shell input text "timer%s25%sseconds"; adb shell input keyevent 66; sleep 4; shot 3-timer
adb shell dumpsys alarm | grep -q "$app" || { echo "no alarm was set"; exit 1; }
tap "Menu"; shot 4-menu; tap "Today"; shot 5-today
adb shell input keyevent 3; sleep 28
adb shell dumpsys notification --noredact | grep -q "Time's up" && echo "ok: the timer rang in the background" || { echo "the timer didn't ring"; shot no-ring; exit 1; }
adb shell cmd statusbar expand-notifications; sleep 3; shot 6-notification; adb shell cmd statusbar collapse
if adb root >/dev/null 2>&1; then sleep 4; adb wait-for-device; adb shell am start -n "$app/.WidgetConfigActivity" --ei appWidgetId 1; sleep 5; shot 7-widget; fi
adb shell am force-stop "$app"; adb shell am start -W -n "$app/.MainActivity"; sleep 8; shot 8-again
adb logcat -d > "$out/log.txt"
if grep -A 12 "FATAL EXCEPTION" "$out/log.txt" | grep -q "$app"; then grep -A 30 "FATAL EXCEPTION" "$out/log.txt" | head -60; exit 1; fi
grep -E "chromium.*(CONSOLE|ERROR)" "$out/log.txt" | head -20 || true
echo "ok: no crashes"
