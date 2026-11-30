# 没有数据线怎么调试

两条可用路径，按方便程度排序：

| 方式 | 前提 | 体验 |
| --- | --- | --- |
| A. 无线调试（adb pair） | 手机 Android 11+，与电脑同一 Wi-Fi | 最接近真机，输入法、微信、读屏全都能测 |
| B. 本机模拟器 | 电脑支持 WHPX/Hyper-V（本机已确认可用） | 不用手机，适合验证界面与逻辑；没有微信聊天记录 |

Android 10 及以下的「无线调试」需要先用 USB 执行 `adb tcpip 5555`，没有线就用不了，只能走 B。

---

## A. 无线调试（推荐）

手机：

1. 设置 → 关于手机 → 连点「版本号」开启开发者选项。
2. 设置 → 系统 → 开发者选项 → 打开「无线调试」。
3. 点「使用配对码配对设备」，屏幕会显示 `IP:端口` 和 6 位配对码（这个端口每次都不一样）。

电脑（`adb` 在 `C:\Users\19191\AndroidSdk\platform-tools\adb.exe`）：

```bash
adb pair 192.168.1.23:37123      # 输入手机上的 6 位配对码
adb connect 192.168.1.23:5555    # 端口用「无线调试」主页面显示的那个
adb devices                      # 应出现 192.168.1.23:5555  device
```

之后所有命令都和插线一样：

```bash
adb install -r AiIme-1.0.0-debug.apk
adb shell ime enable com.aiime.keyboard/.ime.AiImeService
adb shell ime set com.aiime.keyboard/.ime.AiImeService
adb shell settings put secure enabled_accessibility_services \
  com.aiime.keyboard/com.aiime.keyboard.context.ScreenReaderService
adb logcat -s AiIme
```

在 IDEA 里：设备下拉选 `192.168.1.23:5555`，直接 `Shift+F9` / Attach。

常见问题：

| 现象 | 处理 |
| --- | --- |
| `adb pair` 连不上 | 端口填错（配对端口 ≠ 连接端口）；关掉手机 VPN；确认同一网段 |
| `failed to connect` | 无线调试页关掉再开，端口会变；重新 `adb connect` |
| 设备列表空 | 电脑防火墙拦了 adb；或路由器开了 AP 隔离 |
| 断线后重连 | 一般 `adb connect` 即可，配对信息手机端会保留 |
| 传输慢、断流 | 换 5GHz Wi-Fi；关掉手机的省电限制 |

补充：连上后可以用 `scrcpy --tcpip` 把手机画面投到电脑，鼠标键盘直接操作，调试输入法比盯着小屏舒服。

---

## B. 本机模拟器（已在本机验证可加速）

本机检测结果：

```
emulator -accel-check
WHPX(10.0.19045) is installed and usable.
```

> **本机实测结论**：镜像与 AVD 已经装好（`aiime`），APK 能装、首页能正常渲染（见 `screenshots/11_home.png`）。但这台 2 核 i5-7200U 跑软件渲染时 `system_server` / `SystemUI` 反复 ANR，交互测试做不完。要么用下面的小分辨率参数，要么直接走 A。
>
> 已实测通过的命令：`emulator -accel-check` → `WHPX(10.0.19045) is installed and usable`；开机约 4~6 分钟。

装镜像并建 AVD（一次性，约 1.3GB，**本机已完成，可跳过**）：

```bash
cd C:/Users/19191/AndroidSdk/cmdline-tools/latest/bin
yes | sdkmanager --sdk_root=C:/Users/19191/AndroidSdk "emulator" "system-images;android-34;google_apis;x86_64"

./avdmanager create avd -n aiime -k "system-images;android-34;google_apis;x86_64" -d pixel_5
```

启动（`-gpu swiftshader_indirect` 是软件渲染兜底，机器有独显可换 `auto`）：

```bash
C:/Users/19191/AndroidSdk/emulator/emulator.exe -avd aiime -no-snapshot \
  -memory 2048 -cores 2 -skin 720x1280 -gpu swiftshader_indirect
```

`-skin 720x1280` 能显著降低软件渲染负担；进系统后如果字太大，执行 `adb shell wm density 320` 恢复成 360dp 宽度。

IDEA 里设备下拉会出现 `aiime`，直接 Debug；或命令行：

```bash
adb install -r AiIme-1.0.0-debug.apk
adb shell ime enable com.aiime.keyboard/.ime.AiImeService
adb shell ime set com.aiime.keyboard/.ime.AiImeService
adb shell settings put secure enabled_accessibility_services \
  com.aiime.keyboard/com.aiime.keyboard.context.ScreenReaderService
adb shell settings put secure accessibility_enabled 1
```

模拟器上的限制与对策：

- **没有微信**：google_apis 镜像不带微信。验证读屏可以用系统「信息」App（发几条消息形成列表），或 `adb install` 一个微信 APK（需自己提供）。
- **没有 Play 商店**：google_apis 镜像没有；要商店得下 `google_apis_playstore` 镜像，但该镜像不能 `adb root`。
- **配置账号不用手点**：debug 包支持 `run-as`，可以直接写配置：

```bash
adb shell run-as com.aiime.keyboard sh -c 'cat > /data/data/com.aiime.keyboard/shared_prefs/aiime_prefs.xml' <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
  <string name="providers">[{"id":"mock","type":"CUSTOM","name":"Mock","baseUrl":"http://10.0.2.2:8787/v1","model":"mock-model","apiKey":"test","enabled":true}]</string>
  <string name="active_provider">mock</string>
  <boolean name="seeded" value="true" />
</map>
XML
adb shell am force-stop com.aiime.keyboard
```

  配合本机 `python tools/mock_server.py`，`10.0.2.2` 就是宿主机，整条链路（读屏 → 提示词 → 解析 → 卡片）都能跑通，且不花额度。
- **截图**：`adb exec-out screencap -p > shot.png`。

---

## C. 完全不依赖设备

只想验证提示词与解析逻辑时，可以不走 Android：

1. `python tools/mock_server.py`，把 `ReplyEngine` 拼出来的 prompt 粘进任意大模型对话验证效果。
2. 关键纯逻辑（`ReplyEngine.parse`、`ScreenTextExtractor.clean`）可以抽成 JVM 单测，`./gradlew test` 跑，不用装任何 App。

输入法窗口、读屏、上屏这些必须在设备（真机或模拟器）上验证，绕不过去。
