# 调试指南

本机工具位置：`C:\Users\19191\AndroidSdk\platform-tools\adb.exe`（下文简称 `adb`）。

## 0. 准备

1. 手机开启「开发者选项 → USB 调试」，数据线连接，`adb devices` 能看到设备。
2. 或者用模拟器：Android Studio → Device Manager → 建 API 34 的 AVD。
3. 安装：

```bash
adb install -r AiIme-1.0.0-debug.apk
```

## 1. 一条命令启用输入法和读屏

比手点设置快很多，也方便反复重装后恢复：

```bash
# 启用并切换输入法
adb shell ime enable com.aiime.keyboard/.ime.AiImeService
adb shell ime set com.aiime.keyboard/.ime.AiImeService

# 启用无障碍（读屏）
adb shell settings put secure enabled_accessibility_services \
  com.aiime.keyboard/com.aiime.keyboard.context.ScreenReaderService
adb shell settings put secure accessibility_enabled 1
```

检查是否生效：

```bash
adb shell ime list -a | grep aiime
adb shell settings get secure enabled_accessibility_services
```

> 无障碍偶尔需要进「设置 → 无障碍」看一眼开关状态，或重启应用后再触发一次。

## 2. 看日志

日志 tag 统一是 `AiIme`（`Diag` 只在 debug 包输出）：

```bash
adb logcat -c
adb logcat -s AiIme
```

关键日志对应关系：

| 日志 | 含义 |
| --- | --- |
| `capture 微信(...) lines=12 chat=true` | 无障碍采集成功 |
| `  tail: 行，我这边两个人 / ...` | 采集到的最后几行，用来判断有没有读错 |
| `generate manual=true provider=DeepSeek/deepseek-chat lines=12` | 开始生成 |
| `prompt 780 chars: ...` | 实际发给模型的提示词（截断 400 字） |
| `POST https://api.deepseek.com/chat/completions` | 请求地址 |
| `HTTP 200 512 chars` / `HTTP 401 {...}` | 返回码与错误体（截断 300 字） |
| `suggest 3: 好呀 ... | 几点 ...` | 解析出的回复 |
| `generate failed` | 异常堆栈 |

崩溃另开一条：

```bash
adb logcat -s AiIme AndroidRuntime
```

## 3. Android Studio 断点

- 直接 `Run → Debug 'app'`，输入法服务跑在本应用进程，断点照常生效。
- 建议断点位置：
  - `ScreenTextExtractor.extract` 返回前 —— 看 `lines` / `isChat` / `draft`；
  - `ReplyEngine.suggest` 里 `AiClient.chat` 之前 —— 看拼出来的 prompt；
  - `AiImeService.renderSuggestions` —— 看解析结果。
- **别在 `onStartInputView` / `onCreateInputView` 长时间停留**，输入法窗口有超时，容易假死或掉焦点。要用断点就先把键盘弹出来再触发「换一批」。
- 想快速看内存里的上下文：Debugger → Evaluate Expression 输入
  `com.aiime.keyboard.context.ScreenContextStore.current`。

## 4. 不花钱调试：本地假接口

`tools/mock_server.py` 模拟 `/chat/completions` 和 `/user/balance`，不消耗真实额度，还能在终端看到完整提示词：

```bash
python tools/mock_server.py     # 0.0.0.0:8787
```

应用里新增账号：

| 项 | 值 |
| --- | --- |
| 类型 | 自定义（OpenAI 兼容） |
| Base URL | 模拟器 `http://10.0.2.2:8787/v1`；真机 `http://电脑局域网IP:8787/v1` |
| 模型 | `mock-model` |
| API Key | 任意非空（如 `test`） |

注意事项：

- debug 包已经在 `app/src/debug/AndroidManifest.xml` 开了 `usesCleartextTraffic`，所以能用 `http://`；release 包不允许明文。
- 真机连不上先查防火墙是否放行 8787，以及手机和电脑是否同一网段。
- 服务端每次请求都会打印 prompt，可以直接确认读屏内容有没有问题。

## 5. 验证读屏内容

想对照系统看到的控件树：

```bash
adb shell uiautomator dump /sdcard/ui.xml
adb pull /sdcard/ui.xml
```

打开 XML 搜索聊天气泡文字，和日志里的 `capture ... tail` 对比。差异大说明：

- 该界面对无障碍暴露的文字很少（自绘 / WebView / 隐私开关）；
- 或命中了错误的列表容器（`findListContainer` 取“文字最多”的那个，侧边栏、朋友圈可能被误选）。

## 6. 常见问题

| 现象 | 排查 |
| --- | --- |
| 键盘列表里没有「轻语输入法」 | `adb shell ime list -a`；确认 APK 装的是当前版本 |
| 切换后仍是系统键盘 | 重新 `ime set`；或重启当前聊天应用 |
| 一直提示「打开聊天界面后会自动读取」 | 无障碍没连上：`adb shell dumpsys accessibility | findstr aiime` |
| 读到的内容不对（标题、时间、按钮混进来） | 正常范围，`ScreenTextExtractor.noise` 里加词；或改用日志 tail 判断是否只是尾部噪声 |
| 点「换一批」没反应 | 正在请求中（`generating` 期间按钮无效），或上次 prompt 完全相同被去重 |
| 生成失败 401 | Key 无效；日志里有接口返回体 |
| 生成失败 404 | Base URL 多了/少了 `/v1`；代码会自动拼 `/chat/completions` |
| 生成很慢 | 默认读超时 60s（`AiClient.TIMEOUT_READ`），可下调 |
| 改完代码行为没变 | 重装 APK 后必须重新 `ime set`（系统会缓存输入法服务） |
| 键盘弹不出/闪一下就收 | 看 `AndroidRuntime`；常见是主题或 `setBackgroundDrawable` 相关异常 |

## 7. 发版前

- `Diag` 依赖 `BuildConfig.DEBUG`，release 自动静默，不用删日志。
- `usesCleartextTraffic` 只在 debug 源码集，release 不受影响。
- `./gradlew assembleRelease` 目前复用 debug 签名，上架前换成自己的 keystore。

## 8. 开启无障碍：各厂商路径

应用里点「去授权」会先给路径提示，再尝试直达本服务的详情页（部分 ROM 会忽略，只能落到列表）。手动找时注意：**要的是「无障碍」，不是「辅助功能」**——后者是截屏、手势唤醒、单手模式那些。

| 品牌 | 路径 |
| --- | --- |
| 小米 / 红米（MIUI、HyperOS） | 设置 → 更多设置 → 无障碍 → 滑到底「已下载的应用」→「轻语 · 屏幕内容读取」→ 打开 → 允许 |
| 华为 / 荣耀 | 设置 → 辅助功能 → 无障碍 → 已安装的服务 → 轻语 |
| OPPO / 一加 / realme（ColorOS） | 设置 → 系统设置 → 无障碍 → 已下载的应用 → 轻语 |
| vivo（OriginOS） | 设置 → 快捷与辅助 → 无障碍 → 已下载的服务 → 轻语 |
| 三星 | 设置 → 辅助功能 → 已安装的服务 → 轻语 |
| 原生 Android / Pixel | 设置 → 无障碍 → 已下载的应用 → 轻语 |

找不到时的通用办法：在设置顶部搜索框输入「无障碍」，点搜索结果里的「无障碍」；仍没有就重启一次手机，系统重新扫描服务。

开启后系统还会弹一次权限确认，选「允许」（部分机型要再点「仍然允许」或验证锁屏密码）。

命令行等价操作（无线调试连上后）：

```bash
adb shell settings put secure enabled_accessibility_services \
  com.aiime.keyboard/com.aiime.keyboard.context.ScreenReaderService
adb shell settings put secure accessibility_enabled 1
```
