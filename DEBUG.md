# 调试指南

本机工具位置：`C:\Android\sdk\platform-tools\adb.exe`（已加入用户 PATH，新开的终端直接敲 `adb` 即可；老终端要重启）。

## 0. 准备

1. 手机开启「开发者选项 → USB 调试」，数据线连接，`adb devices` 能看到设备。
2. 或者用模拟器：Android Studio → Device Manager → 建 API 34 的 AVD。
3. 安装：

```bash
adb install -r AiIme-1.0.0-debug.apk
```

### 魅族 20 Pro（Flyme 10 / Android 13）

1. **开发者选项**：设置 → 关于手机 → 连续点「版本号」7 次（要输锁屏密码）。Flyme 10 的入口也可能叫「软件版本」。
2. 设置 → 系统 → 开发者选项 → 打开「USB 调试」。下面那个「USB 调试（安全设置）」是给自动化工具用的，要登录 Flyme 账号，**不用开**。
3. 插线后下拉通知栏，把 USB 用途从「仅充电」改成「**传输文件 / MTP**」。选仅充电时 `adb devices` 经常是空的。
4. 手机弹「允许 USB 调试吗？」→ 勾「一律允许」→ 允许。**Flyme 部分版本要求先登录 Flyme 账号才会弹这个框**，没弹就先登账号、撤销授权、重新插线。
5. 电脑端确认：

```bash
adb devices
# 正常输出：  <序列号>	device
# unauthorized = 手机上的授权弹窗没点；offline = 换根线或重插
```

6. Flyme 会限制后台，输入法容易被冻：设置 → 应用管理 → 轻语输入法 → 耗电管理/后台运行 → **允许后台运行**，并关掉「应用速冻」。
7. 切换输入法：设置 → 系统 → 语言和输入法 → 当前输入法 → 轻语输入法。或者直接跑下面的 `ime set`。

Windows 驱动一般免装（识别成 Android ADB Interface）。设备管理器里有黄色感叹号就装 Google USB Driver，或换 USB 2.0 口。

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
| `adb devices` 空的 | USB 用途改成「传输文件」；换线换口；Flyme 需登录账号才弹授权框 |
| `adb devices` 显示 unauthorized | 手机上点「允许」并勾「一律允许」；没弹就开发者选项里「撤销 USB 调试授权」后重插 |
| 输入法被系统自动切回 / 键盘闪退 | Flyme 后台限制：应用管理 → 轻语输入法 → 允许后台运行，关闭「应用速冻」 |
| 键盘列表里没有「轻语输入法」 | `adb shell ime list -a`；确认 APK 装的是当前版本 |
| 切换后仍是系统键盘 | 重新 `ime set`；或重启当前聊天应用 |
| 状态栏提示「暂未读取到聊天内容，请稍后重试」（无障碍没授权时是「点此开启」） | 无障碍没连上：`adb shell dumpsys accessibility | findstr aiime`；也可点状态栏文字直接跳系统无障碍设置 |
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
| 魅族 / 魅蓝（Flyme） | 设置 → 辅助功能 → 无障碍 → 已下载的服务 →「轻语 · 屏幕内容读取」→ 打开。Flyme 10 若没找到，先看「设置 → 无障碍」一级入口 |
| 小米 / 红米（MIUI、HyperOS） | 设置 → 更多设置 → 无障碍 → 滑到底「已下载的应用」→「轻语 · 屏幕内容读取」→ 打开 → 允许 |
| 华为 / 荣耀 | 设置 → 辅助功能 → 无障碍 → 已安装的服务 → 轻语 |
| OPPO / 一加 / realme（ColorOS） | 设置 → 系统设置 → 无障碍 → 已下载的应用 → 轻语 |
| vivo（OriginOS） | 设置 → 快捷与辅助 → 无障碍 → 已下载的服务 → 轻语 |
| 三星 | 设置 → 辅助功能 → 已安装的服务 → 轻语 |
| 原生 Android / Pixel | 设置 → 无障碍 → 已下载的应用 → 轻语 |

找不到时的通用办法：在设置顶部搜索框输入「无障碍」，点搜索结果里的「无障碍」；仍没有就重启一次手机，系统重新扫描服务。

开启后系统还会弹一次权限确认，选「允许」（部分机型要再点「仍然允许」或验证锁屏密码）。

> **魅族 / Flyme 实测（2026-12，MEIZU 20 Pro / Android 16）**：早前版本用 `settings put secure enabled_accessibility_services` 写进去会被系统立刻移除；2026-12-08 复测**该命令已生效**（`dumpsys accessibility` 能看到 Bound services = 轻语 · 屏幕内容读取）。但 `am force-stop` 或 `install -r` / 卸载重装之后，Flyme 一定会把读屏从启用列表摘掉，看着就是键盘顶栏变成「无障碍权限未获取」，重写一次即可，别以为是代码坏了。

命令行等价操作（无线调试连上后）：

```bash
adb shell settings put secure enabled_accessibility_services \
  com.aiime.keyboard/com.aiime.keyboard.context.ScreenReaderService
adb shell settings put secure accessibility_enabled 1
```

## 9. 电脑端一键装到手机（Windows / Git Bash）

**日常就用这个，别手工卸载重装**：

```bash
bash deploy.sh        # 编译 + 覆盖安装 + 自动恢复输入法/无障碍
bash deploy.sh -s     # 跳过编译，只装现有 APK
bash deploy.sh -l     # 装完顺便拉起 App
```

`deploy.sh` 只走 `adb install -r`，数据、API Key、词库全部保留。下面是它内部做的事和异常时的处理办法。


本机环境变量总长约 37 KB，超过 Windows 32 KB 限制，直接跑 `./gradlew` 会报
`xargs: environment is too large for exec`。用精简环境跑：

```bash
env -i HOME=/c/Users/Administrator_junjie USERPROFILE='C:/Users/Administrator_junjie' \
  SYSTEMROOT='C:/Windows' PATH='/c/Program Files/Java/jdk-17/bin:/usr/bin:/bin:/c/Windows/System32' \
  JAVA_HOME='C:/Program Files\Java\jdk-17' ANDROID_HOME='C:/Android/sdk' \
  ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 签名不一致（INSTALL_FAILED_UPDATE_INCOMPATIBLE）

说明手机上装的是另一台机器 / 另一份 debug.keystore 签的包，`-r` 覆盖不了。备份数据后重装：

```bash
# 1) 备份（应用是 debuggable，run-as 能读私有目录）
MSYS_NO_PATHCONV=1 adb exec-out "run-as com.aiime.keyboard tar -cf - shared_prefs files" > "$(cygpath -w /tmp/aiime_data.tar)"
# 2) 重装
adb uninstall com.aiime.keyboard && adb install -r app/build/outputs/apk/debug/app-debug.apk
# 3) 还原（adb 是 Windows 程序，本地路径要 cygpath，远端路径加 MSYS_NO_PATHCONV）
MSYS_NO_PATHCONV=1 adb push "$(cygpath -w /tmp/aiime_data.tar)" /data/local/tmp/aiime_data.tar
MSYS_NO_PATHCONV=1 adb shell "run-as com.aiime.keyboard tar -xf /data/local/tmp/aiime_data.tar -C /data/data/com.aiime.keyboard"
# 4) 重设默认输入法 + 重写无障碍
MSYS_NO_PATHCONV=1 adb shell ime set com.aiime.keyboard/.ime.AiImeService
MSYS_NO_PATHCONV=1 adb shell "settings put secure enabled_accessibility_services com.aiime.keyboard/com.aiime.keyboard.context.ScreenReaderService; settings put secure accessibility_enabled 1"
```

要点：`install -r` 会重置默认输入法和无障碍绑定；重装后第一次唤起键盘偶尔不弹，再点一次输入框、或 `ime set` 一次即可。

2026-12-09 实测补充：手机上原包（v1.1.0）是从 Gitee Release 下载安装的，签名与本机 `~/.android/debug.keystore` 不同，所以本机 `assembleDebug` 一定装不上，报的就是这个错。Git Bash 下整包备份一条命令即可（119MB 含 rime 词典，二进制重定向安全），比 `push` 往返更省事：

```bash
adb exec-out run-as com.aiime.keyboard tar -cf - . > backup_aiime_data.tar
# 还原：cat 由 shell 用户读 /data/local/tmp，管道喂给 run-as，绕开目录权限
adb push backup_aiime_data.tar /data/local/tmp/aiime_data.tar
adb shell "cat /data/local/tmp/aiime_data.tar | run-as com.aiime.keyboard tar -xf -"
```

### 2026-12-09 魅族 20 Pro（Android 16 / API 36）：升级到 v1.2.0 报「安装包无效或不兼容」

现象：App 内更新能下载完、能拉起安装器，但系统弹「安装包无效或不兼容」。`adb install -r` 还原出真实错误：

```
INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package com.aiime.keyboard
signatures do not match newer version; ignoring!
```

原因：机上装的是**别处编的 debug 包**（证书 `CN=Android Debug`, SHA-256 `8a47b82c…`），
新发版用 `keystore/aiime-release.jks`（`8d7abb84…`），两张证书不同，覆盖不了。
注意 Flyme 把签名冲突笼统显示成「安装包无效或不兼容」，别被文案带偏，先 `adb install -r` 拿错误码。

坑点：**正式包不可调试，装完 `run-as` 就失效了**，数据没法再还原。
所以不能「卸载 → 直接装 release → 想还原」，必须借道 debug 包：

```bash
D="-s <序列号>"
# 1) 备份（此时机上还是 debuggable 的旧包）
adb $D exec-out "run-as com.aiime.keyboard tar -cf - ." > backup_meizu.tar
# 2) 卸载 + 装 debug 包（与 release 同证书，见 build.gradle.kts 注释）
adb $D uninstall com.aiime.keyboard
adb $D install app/build/outputs/apk/debug/app-debug.apk
# 3) 还原
adb $D push backup_meizu.tar /data/local/tmp/aiime_data.tar
adb $D shell "run-as com.aiime.keyboard tar -xf /data/local/tmp/aiime_data.tar -C /data/data/com.aiime.keyboard"
# 4) 同证书同 versionCode，直接覆盖成正式包，数据原样保留
adb $D install -r app/build/outputs/apk/release/app-release.apk
# 5) 重设输入法（必须 ime enable，光 ime set 会报 Unknown input method）
adb $D shell "ime enable com.aiime.keyboard/.ime.AiImeService"
adb $D shell "ime set com.aiime.keyboard/.ime.AiImeService"
adb $D shell "settings put secure enabled_accessibility_services com.aiime.keyboard/com.aiime.keyboard.context.ScreenReaderService; settings put secure accessibility_enabled 1"
```

魅族这台分辨率 1440x3200：`screencap` 回来的图显示宽度 483，换算比例 ≈2.98，`input tap` 坐标要乘这个系数。

## 10. 换电脑构建 / 发版

发版包必须用同一张证书签，否则所有已装用户都会遇到 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`（Flyme 显示「安装包无效或不兼容」）。

### 必须带走的两样东西

| 文件 | 内容 | 现在在哪 |
|---|---|---|
| `keystore/aiime-release.jks` | 正式签名密钥库（alias `aiime`） | 仓库根目录，**已 gitignore** |
| `local.properties` 里的三项 | `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_PASSWORD` / `RELEASE_KEY_ALIAS` | 仓库根目录，**已 gitignore** |

证书指纹（核对基准）：

```
SHA-256: 8d7abb84824723d74f7ef1901da647416fc6da7cad27f6d50e8933e5d03fa5e0
DN:      CN=Junjie, OU=AiIme, O=AiIme, L=Beijing, ST=Beijing, C=CN
```

传输建议：`7z a -p -mhe=on aiime-signing.7z keystore local.properties`，密码单独记在密码管理器里。
**不要**放进仓库、不要走聊天工具明文发。

### 两道自动闸门（已内置）

1. **Gradle**：缺 `keystore/aiime-release.jks` 时，任何 release 任务直接失败，不再静默退回 debug 签名：

   ```
   缺少正式签名文件 keystore/aiime-release.jks，拒绝打 release 包。
   ```

   `assembleDebug` 不受影响，新电脑上照样能编着调试。

2. **release.sh**：打完包比对证书指纹，不一致就中止，不发版：

   ```
   证书: CN=Junjie, OU=AiIme, ...
   SHA-256: 8d7abb84...
     ✓ 与正式证书一致
   ```

   指纹可用 `EXPECTED_CERT_SHA256=...` 覆盖，仅换证书时才会用到。

### 证书丢了会怎样

没有任何补救手段。签名不同的包装不上，只能让用户卸载重装，本地数据（配置、rime 用户词典）全部丢失，
且客户端 `Updater.verifySigner` 会把新包当成「被替换的包」直接拒绝。
所以 `aiime-release.jks` 至少要有两份离线备份（U 盘 / 加密网盘 / 密码管理器附件）。

### 顺带：构建不可复现

同一份代码两次 `assembleRelease`，APK 的 sha256 不同（zip 时间戳 + 签名块随机）。
改完代码重新构建后必须重新发版、重新贴哈希，不能沿用旧说明里的 sha256。
