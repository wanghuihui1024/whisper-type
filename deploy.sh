#!/usr/bin/env bash
# 一键部署到手机：编译 -> 覆盖安装（不清数据）-> 恢复输入法/无障碍绑定
#
# 用法（在项目根目录）：
#   bash deploy.sh            # 编译 + 装机
#   bash deploy.sh -s         # 跳过编译，只装现有 APK
#   bash deploy.sh -l         # 装完顺便拉起 App
#
# 前置：USB 已连、`adb devices` 能看到设备、手机已授权调试。

set -euo pipefail

PKG=com.aiime.keyboard
IME=$PKG/.ime.AiImeService
A11Y=$PKG/$PKG.context.ScreenReaderService
APK=app/build/outputs/apk/debug/app-debug.apk

SKIP_BUILD=0
LAUNCH=0
for arg in "$@"; do
  case "$arg" in
    -s|--skip-build) SKIP_BUILD=1 ;;
    -l|--launch) LAUNCH=1 ;;
    *) echo "未知参数: $arg"; exit 2 ;;
  esac
done

# ---------- 0. 设备 ----------
if ! adb get-state >/dev/null 2>&1; then
  echo "✗ 没检测到设备。检查数据线 / USB 调试 / 手机上的授权弹窗。"
  adb devices
  exit 1
fi
echo "✓ 设备: $(adb shell getprop ro.product.model | tr -d '\r')"

# ---------- 1. 编译 ----------
# 本机环境变量约 37 KB，超过 Windows 32 KB exec 限制，直接跑 gradlew 会报
# "xargs: environment is too large for exec"。所以用 env -i 传一份精简环境。
if [ "$SKIP_BUILD" -eq 0 ]; then
  echo "→ 编译中…"
  env -i \
    HOME="$HOME" \
    USERPROFILE='C:\Users\Administrator_junjie' \
    SYSTEMROOT='C:\Windows' \
    PATH='/c/Program Files/Java/jdk-17/bin:/usr/bin:/bin:/c/Windows/System32' \
    JAVA_HOME='C:\Program Files\Java\jdk-17' \
    ANDROID_HOME='C:\Android\sdk' \
    ./gradlew assembleDebug -q 2>&1 | grep -vE "^w:|warning:" || true
  [ -f "$APK" ] || { echo "✗ 编译失败，没有产出 APK"; exit 1; }
else
  [ -f "$APK" ] || { echo "✗ 没有 APK，先去掉 -s 编译一次"; exit 1; }
fi

# ---------- 2. 覆盖安装 ----------
# 只用 -r，不卸载：数据、API Key、词库全保留。签名不一致时会报
# INSTALL_FAILED_UPDATE_INCOMPATIBLE，那种情况才需要卸载重装（见 DEBUG.md 第 9 节）。
echo "→ 安装…"
adb install -r "$APK" | tail -1

# ---------- 3. 恢复绑定 ----------
# install -r 之后 Flyme 会把读屏摘出启用列表，默认输入法也可能被重置成搜狗。
cur_ime=$(adb shell settings get secure default_input_method | tr -d '\r')
if [ "$cur_ime" != "$IME" ]; then
  adb shell ime enable "$IME" >/dev/null 2>&1 || true
  adb shell ime set "$IME" >/dev/null 2>&1 || true
  echo "✓ 默认输入法已切回轻语（原为 $cur_ime）"
else
  adb shell ime set "$IME" >/dev/null 2>&1 || true   # 重新选中，触发 IME 重新加载
  echo "✓ 默认输入法已是轻语"
fi

cur_a11y=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
case "$cur_a11y" in
  *"$A11Y"*) echo "✓ 无障碍绑定还在" ;;
  *)
    adb shell "settings put secure enabled_accessibility_services $A11Y"
    adb shell settings put secure accessibility_enabled 1
    sleep 1
    if adb shell "dumpsys accessibility | grep -q aiime"; then
      echo "✓ 无障碍已重新启用"
    else
      echo "! 无障碍没绑上，去设置 → 无障碍 → 已下载的服务 → 轻语 手动开一次"
    fi
    ;;
esac

[ "$LAUNCH" -eq 1 ] && adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1

echo "完成。切到任意聊天窗口，点输入框即可测试。"
