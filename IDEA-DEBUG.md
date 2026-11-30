# 用 IntelliJ IDEA Ultimate 调试

本机环境：`C:\Program Files\JetBrains\IntelliJ IDEA 2023.2.8`，自带 `plugins/android`、`android-gradle-dsl`、`design-tools`，可以直接当 Android Studio 用来跑和断点，不用另装 Android Studio。

## 一、一次性配置

1. **打开项目**：`File → Open` 选 `E:\WorkBuddyFile\轻语type\AiIme`（有 `settings.gradle.kts` 的那层），信任项目。
2. **项目 SDK**：`File → Project Structure → Project`，SDK 选 JDK 17，Language level 17。
3. **Gradle JVM**：`Settings → Build, Execution, Deployment → Build Tools → Gradle`，
   - Gradle JVM：`jdk-17`（不要用 IDEA 自带 JBR 11）
   - Build and run using：`Gradle`
   - 勾选 `Use Gradle from: gradle-wrapper.properties`（项目已带 wrapper 8.9）
4. **Android SDK**：`Settings → Languages & Frameworks → Android SDK`，
   - SDK 路径填 `C:\Users\19191\AndroidSdk`（已有的那一份，含 API 34 + build-tools 34.0.0 + platform-tools）
   - 项目里的 `local.properties` 已经指向该路径，通常不用改
5. **同步**：Gradle 面板点刷新（`Ctrl+Shift+O`）。第一次会下载 AGP/Kotlin 依赖，几分钟。

## 二、最方便：Android App 运行配置（改代码即调试）

1. 连手机（USB 调试）或启动 AVD。
2. `Run → Edit Configurations → + → Android App`：
   - Module：`app`
   - Deploy：`Default APK`
   - Target：选你的设备
   - Launch：调界面选 `Default Activity`；只调输入法选 `Nothing`（少一次 Activity 启动）
3. `Shift+F9`（Debug）。IDEA 会 Gradle 构建 → 安装 → 启动 → 自动挂调试器。
4. 装完后如果输入法被系统切回默认键盘，执行一次：

```bash
adb shell ime set com.aiime.keyboard/.ime.AiImeService
```

重装 APK 后系统会保留「已启用」，但当前生效的输入法常常回退，这一步别省。

断点建议：

| 位置 | 看什么 |
| --- | --- |
| `ScreenTextExtractor.extract` 末尾 | `lines`、`isChat`、`draft` 是否读对 |
| `ReplyEngine.suggest` 里 `AiClient.chat` 之前 | 拼出来的 prompt |
| `AiImeService.renderSuggestions` | 解析出的候选 |
| `AiClient.request` | 请求地址、状态码、错误体 |

`Evaluate Expression` 里可以直接敲 `ScreenContextStore.current` 看内存中的上下文。

## 三、只调输入法：Attach 到进程

输入法服务由系统拉起，跟 Activity 启动无关，所以「先跑起来再挂」更贴近真实场景：

1. 手机正常打开应用一次（或从桌面启动）。
2. 切换到轻语输入法，让 IME 进程活着。
3. 工具栏 `Attach debugger to Android process`（甲虫+箭头图标，在设备下拉旁边），选 `com.aiime.keyboard`。
4. 断点立刻生效；再点输入框触发 `onStartInputView`。

如果列表里看不到进程：先 `adb shell am start -n com.aiime.keyboard/.MainActivity` 再刷新。

## 四、兜底：JDWP 远程附加（插件抽风时）

IDEA 的 Android 插件对 AGP 版本敏感，若同步/附加异常，用纯 JVM 远程调试，跟 Android 插件无关：

```bash
tools/attach-debug.sh          # 强制等待调试 + 端口转发 5005
tools/attach-debug.sh reset    # 调试完清掉
```

然后在 IDEA 建一个 `Remote JVM Debug` 配置：Host `localhost`、Port `5005`、Use module classpath 选 `app`，点 Debug。

原理：`am set-debug-app -w` 让进程启动即挂起，`adb forward tcp:5005 jdwp:<pid>` 把调试端口转到本机。

## 五、IDEA 相对 Android Studio 的差异

- 有 `design-tools`，XML 布局可以预览；但 AGP 8.5.2 可能提示「版本过新」。真报错就把 `build.gradle.kts` 里 AGP 降到 `8.2.2`（Gradle 8.9 仍兼容），布局预览会恢复正常。
- 没有 Layout Inspector、Device File Explorer 面板；需要时用 `adb shell` / `adb pull` 代替。
- Profiler 插件存在，CPU/内存采样可用。

## 六、每个循环的最短路径

```bash
# 终端：只重装，不改输入法设置
./gradlew installDebug && adb shell am force-stop com.aiime.keyboard
```

然后 IDEA 里 `Shift+F9` 或直接点「Attach」。改 Kotlin 代码热重载不适用，必须重装。

## 七、注意

- 不要在 `onStartInputView` / `onCreateInputView` 停太久，输入法窗口有超时，会被系统收回。
- 调试读屏时，聊天界面要保持在前台，键盘要可见（`ScreenReaderService` 只在 IME 可见时采集）。
- `Diag` 日志仍可用：`adb logcat -s AiIme`。
