#!/usr/bin/env bash
# Attach a JVM debugger (IntelliJ IDEA / Android Studio "Remote JVM Debug")
# to the AiIme input-method process.
#
#   tools/attach-debug.sh          # build-independent: start app, wait, forward port 5005
#   tools/attach-debug.sh reset    # clear debug-app flag and port forward
#
# Requires: adb on PATH, debug APK already installed.

set -euo pipefail

ADB="${ADB:-adb}"
PKG="com.aiime.keyboard"
ACT="$PKG/.MainActivity"
PORT="${PORT:-5005}"

if [ "${1:-start}" = "reset" ]; then
  "$ADB" shell am clear-debug-app >/dev/null 2>&1 || true
  "$ADB" forward --remove "tcp:$PORT" >/dev/null 2>&1 || true
  echo "cleared debug-app flag and tcp:$PORT forward"
  exit 0
fi

if [ -z "$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}')" ]; then
  echo "no device/emulator connected"
  exit 1
fi

echo "installed? $("$ADB" shell pm list packages | grep -c "$PKG" || true)"
"$ADB" shell am force-stop "$PKG" || true
"$ADB" shell am set-debug-app -w --persistent "$PKG"
"$ADB" shell am start -n "$ACT" >/dev/null 2>&1 || true

PID=""
for _ in $(seq 1 20); do
  PID="$("$ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r\n' || true)"
  [ -n "$PID" ] && break
  sleep 0.5
done

if [ -z "$PID" ]; then
  echo "process not started; open the app manually once, then rerun"
  exit 1
fi

"$ADB" forward --remove "tcp:$PORT" >/dev/null 2>&1 || true
"$ADB" forward "tcp:$PORT" "jdwp:$PID" >/dev/null

cat <<EOF
process   : $PKG (pid $PID)
forwarded : localhost:$PORT -> jdwp:$PID

In IntelliJ IDEA:
  Run -> Edit Configurations -> + -> Remote JVM Debug
  Host = localhost, Port = $PORT, Use module classpath = app

Then switch to the IME keyboard and set breakpoints.
Reset afterwards: tools/attach-debug.sh reset
EOF
