#!/usr/bin/env bash
# 装 debug 包到真机，自动点掉 vivo 的「继续安装」确认页。
#
# 背景：iQOO/vivo 的「安全守护」会把外部来源的包拦一次，弹安装器确认页。
# `adb install` 会一直卡在那儿等点击；`pm install` 也不稳（有时直接
# INSTALL_FAILED_ABORTED: User rejected permissions）。
# 这里的做法：后台跑 adb install，同时轮询前台是不是安装器，
# 是就把确认按钮点掉，装完用 lastUpdateTime 证明真的装上了。
#
# 用法：
#   bash install.sh           # 先编译再装
#   bash install.sh nobuild   # 直接装上一次的 APK
set -uo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
ADB="${ADB:-C:/Users/19191/AndroidSdk/platform-tools/adb.exe}"
PKG="${PKG:-com.aiime.keyboard}"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
export MSYS_NO_PATHCONV=1
# adb.exe 是 Windows 程序，MSYS 路径（/e/...）它读不了，转成 E:/...
APK_WIN="$(cygpath -m "$APK")"
ROOT_WIN="$(cygpath -w "$ROOT")"
LOG="${TMPDIR:-/tmp}/aiime_install.log"

if [ "${1:-build}" != "nobuild" ]; then
  echo "==> 编译"
  # Git Bash 直接跑 ./gradlew 会报 xargs: environment is too large for exec，交给 PowerShell
  powershell -NoProfile -Command "Set-Location '$ROOT_WIN'; .\gradlew.bat assembleDebug --console=plain -q" || exit 1
fi

[ -f "$APK" ] || { echo "找不到 $APK，先编译一次"; exit 1; }

before="$("$ADB" shell dumpsys package "$PKG" 2>/dev/null | grep -m1 lastUpdateTime)"

echo "==> 安装（后台跑，前台出现确认页就点掉）"
: > "$LOG"
"$ADB" install -r -d "$APK_WIN" >"$LOG" 2>&1 &
install_pid=$!

# vivo 的按钮文案：先「继续安装」，个别机型再来一次「安装」/「确定」
confirm() {
  local xml="$1" text bounds x1 y1 x2 y2 cx cy
  for text in 继续安装 立即安装 安装 确定 允许; do
    bounds="$(printf '%s' "$xml" | tr '>' '\n' \
      | grep -F "text=\"$text\"" \
      | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1)"
    [ -n "$bounds" ] || continue
    x1="$(printf '%s' "$bounds" | sed -E 's/.*\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\].*/\1/')"
    y1="$(printf '%s' "$bounds" | sed -E 's/.*\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\].*/\2/')"
    x2="$(printf '%s' "$bounds" | sed -E 's/.*\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\].*/\3/')"
    y2="$(printf '%s' "$bounds" | sed -E 's/.*\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\].*/\4/')"
    cx=$(( (x1 + x2) / 2 )); cy=$(( (y1 + y2) / 2 ))
    echo "    点「$text」($cx,$cy)"
    "$ADB" shell input tap "$cx" "$cy" >/dev/null 2>&1
    return 0
  done
  return 1
}

for _ in $(seq 1 120); do
  grep -qE "Success|Failure" "$LOG" && break
  if "$ADB" shell dumpsys activity activities 2>/dev/null | grep -qiE "packageinstaller|installconfirm|InstallApp"; then
    "$ADB" shell uiautomator dump /sdcard/aiime_ui.xml >/dev/null 2>&1
    xml="$("$ADB" shell cat /sdcard/aiime_ui.xml 2>/dev/null)"
    confirm "$xml" || true
    sleep 3
    continue
  fi
  sleep 1
done

wait "$install_pid" 2>/dev/null
out="$(cat "$LOG")"
echo "$out" | tr -d '\r' | tail -3

case "$out" in
  *Success*) ;;
  *) echo "安装失败，日志：$LOG"; exit 1 ;;
esac

after="$("$ADB" shell dumpsys package "$PKG" 2>/dev/null | grep -m1 lastUpdateTime)"
echo "==> 安装时间"
echo "  before: $before"
echo "  after : $after"
# 版本号没变时只有 lastUpdateTime 能证明这次真的装上了
[ "$before" != "$after" ] || { echo "lastUpdateTime 没变，可能装的是同一份 APK"; exit 1; }
echo "==> 完成"
