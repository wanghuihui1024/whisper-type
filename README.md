# 轻语输入法（AiIme）

Android AI 输入法：读屏理解当前对话 → 大模型生成多条回复 → 点选直接上屏。
界面极简：一条状态栏 + 竖排回复卡片。**默认不显示键盘**，只给回复；要自己打字时点右上角「键盘」切回来。

许可证：[GPL-3.0](LICENSE)。本项目内置的 `liblibrime_jni.so` 由 Trime 构建、含 GPL-3.0 代码，
第三方组件与词库的许可情况见 [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md)。

## 功能

| 能力 | 说明 |
| --- | --- |
| AI 回复建议 | 竖排整行卡片（最多 4 条），点一下整句插入输入框；长按复制 |
| 两种模式 | 默认「建议模式」不显示键盘，只占约 1/3 屏；点「键盘」切到手动输入，再点「建议」切回 |
| 读屏理解上下文 | 无障碍服务按屏幕顺序取当前界面文字，自动定位聊天列表容器，过滤时间/按钮等噪声 |
| 多账号 | DeepSeek / 豆包（火山方舟）/ WorkBuddy / 任意 OpenAI 兼容端点，可同时配置多个，随时切换 |
| 模型目录 | 内置 21 家服务商（智谱、DeepSeek、豆包、通义、Kimi、MiniMax、混元、文心、星火、阶跃、硅基流动、魔搭、OpenRouter、Groq、Gemini、Ollama…），装好即有默认通道 |
| 账号信息 | DeepSeek 走 `/user/balance` 显示真实余额；其他服务显示本地调用次数、Key 尾号、模型（官方未开放余额接口） |
| 生成控制 | 建议条数 2–4、语气（自然/简洁/热情/幽默）、进入界面自动生成开关 |
| 隐私 | 聊天文字只在内存，生成时才发给你配置的服务商；不落盘、不上传第三方 |
| 设置入口 | 键盘右上角 `⚙` 随时进设置（换模型、换输入方案、调条数）；长按顶部模型名也能进 |
| 中文输入（全拼 / 双拼 / 五笔） | ✅ 内置 Rime 引擎，11 个方案：全拼（明月拼音）、双拼 7 种（自然码/兼容搜狗、紫光、小鹤、微软、智能ABC、拼音加加、四通）、五笔 3 种（86、98、五笔·拼音混输）；**设置页「输入方案」按类型分组，可折叠**，键盘顶部有候选栏，`中/英` 键切换中英，长按 `中/英` 也能换方案 |
| 键盘布局 | ✅ 全键盘 / 九宫格拼音 / 九宫格五笔（设置 → 键盘布局，自动切到对应 Rime 方案） |
| 皮肤 / 明暗 | ✅ 4 款皮肤（晴空、墨玉、青竹、暖沙），每款自带白天 + 夜间两套配色；明暗可选「跟随系统 / 白天 / 夜间」，切换即时生效 |
| 手写输入 | ✅ 键盘右上角「手写」，画完点识别；走百度手写 OCR，需在 设置 → 手写输入 填 API Key / Secret Key |
| 首次引导 | ✅ 装好后第一次打开应用，4 张可左右滑动的图讲清「能干什么 / 怎么开始打字」，最后一张是「开始使用」；看过一次不再出现 |
| 版本更新 | ✅ 打开应用自动检查（12 小时一次），有新版弹窗显示更新说明 + 「立即更新」，应用内下载并拉起系统安装器；设置页可看当前版本、手动检查 |

## 安装（Android 8.0+）

1. 安装 `app-debug.apk`（约 27 MB，含中文词库）。
2. 打开「轻语输入法」→ 点「去开启」→ 系统设置里启用「轻语输入法」。
3. 点「去授权」→ 无障碍里启用「轻语 · 屏幕内容读取」。
4. 直接就能用：默认通道已配好。想换模型去「设置 → 模型服务商」，挑一家填 Key；「设置 → 当前模型」里切换。
5. 在任意输入框切换到「轻语输入法」，打开微信聊天窗口，卡片就会出现建议。

## 账号配置参考

| 服务 | Base URL | 模型 | 备注 |
| --- | --- | --- | --- |
| DeepSeek | `https://api.deepseek.com` | `deepseek-chat` | 支持余额查询 |
| 豆包 · 火山方舟 | `https://ark.cn-beijing.volces.com/api/v3` | `ep-xxxxxxxx` 或 `doubao-1.5-pro-32k-250115` | 需在方舟控制台开通接入点 |
| WorkBuddy | 仅企业开放平台提供 | 控制台给出的 model ID | 桌面端不对外提供 API Key；个人版请用 DeepSeek/豆包 |
| 自定义 | 任意 | 任意 | 中转站 / 本地 Ollama 反代 |

> Base URL 填到版本号为止（`/v1`、`/api/v3`），应用自动拼 `/chat/completions`。
> 账号卡片上的余额来自 `GET {base}/user/balance`，也兼容 `/me` 返回 `username` / `balance` / `points` 等字段。

## 代码结构

```
app/src/main/java/com/aiime/keyboard/
├── MainActivity.kt              首页：启用状态 / 账号卡片 / 偏好
├── OnboardingActivity.kt        首次启动引导：4 张可滑动的功能图 + 开始使用
├── SettingsActivity.kt          设置：当前模型切换、生成参数、上下文、系统入口
├── VendorPickerActivity.kt      模型服务商目录（21 家，分组 + 免费/付费标签）
├── ProviderEditActivity.kt      账号编辑 + 连接测试
├── ime/AiImeService.kt          输入法服务：键盘绘制、按键、回复卡片
├── context/ScreenReaderService.kt   无障碍服务（仅键盘可见时采集）
├── context/ScreenTextExtractor.kt   无障碍树 → 文本行（含噪声过滤）
├── context/ScreenContext.kt         上下文数据 + 内存单例
├── ai/AiClient.kt               OpenAI 兼容 HTTP 客户端 + 余额解析
├── ai/ReplyEngine.kt            提示词构建 + JSON 解析
├── data/Prefs.kt                账号/偏好存储（SharedPreferences）
├── data/Updater.kt              版本检查 / 下载 / 拉起安装器
├── theme/Skin.kt                皮肤取色表：4 款皮肤 × 白天/夜间
├── theme/SkinManager.kt         皮肤 + 明暗模式解析、变更通知（AppCompat 夜间模式同步）
├── theme/SkinDrawables.kt       按皮肤现画键盘背景（按键 / 胶囊 / 卡片 / 圆角底板）
├── ui/UpdatePrompt.kt           新版本弹窗 + 下载进度
├── ui/SnapPager.kt              整页吸附的横向容器（引导页翻页用，无额外依赖）
└── ui/FormUi.kt                 表单行组件
```

## 皮肤与明暗

设置 → 外观：

- **明暗模式**：跟随系统 / 白天 / 夜间。选白天或夜间会覆盖系统深浅色（`AppCompatDelegate`），设置页、键盘一起变。
- **皮肤**：晴空（白底 + 标准蓝）、墨玉（纸感暖白 + 琥珀）、青竹（淡青绿 + 墨绿）、暖沙（米色 + 陶土橙）。每款都有白天、夜间两套配色，选择器里能用当前模式的配色预览。
- 键盘所有颜色都从 `SkinManager.palette()` 取，不再读 `R.color.*`；换肤时输入法整块重建，候选栏、回复卡片、各面板一起换色。

## 调试

见 [DEBUG.md](DEBUG.md)（命令行）、[IDEA-DEBUG.md](IDEA-DEBUG.md)（IDEA Ultimate 断点）、[NO-CABLE-DEBUG.md](NO-CABLE-DEBUG.md)（没有数据线：无线调试 / 模拟器）。命令行版包含：adb 一条命令启用输入法/无障碍、`adb logcat -s AiIme` 日志埋点、Android Studio 断点位置、本地 mock 接口（`tools/mock_server.py`，不消耗额度）、常见故障排查表。

## 构建

```bash
./gradlew assembleDebug      # 产物 app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # 产物 app/build/outputs/apk/release/app-release.apk
```

签名：`keystore/aiime-release.jks` + `local.properties` 里的 `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_PASSWORD`。
debug 和 release **用同一张证书**，手机上才能用 debug 包验证「下载新版本 → 覆盖安装」。
keystore 和密码都不入库，**必须单独备份**——丢了就再也发不出能覆盖安装的新版本。
keystore 缺失时编译会退回 debug 签名（仍能编译，但别拿去发布）。

环境：JDK 17、Android SDK 34、Gradle 8.9（wrapper 已带）。

### 发版要给老用户推更新

一条命令：

```bash
bash release.sh -m "新增功能A；修复问题B"   # 编译 + 算 sha256 + 生成发行版说明（条目用「；」分隔）
bash release.sh -m "..." --publish         # 再自动建 Release 并上传附件（需 GITEE_TOKEN）
```

发版前只改 `app/build.gradle.kts` 的 `versionCode`（必须 +1）和 `versionName`，客户端靠这两个值判断要不要提示。更新说明用「；」分隔条目（一个功能点一条，不要写成一句），弹窗里会逐条编号显示。

更新链路：键盘每次弹出 / 主界面回前台时静默检查（12 小时节流）→ 有新版本在键盘顶部出「有新版本 vX 可用 · 去更新」→ 点击进主界面弹窗 → 下载 → **校验签名** → 拉起系统安装器。用户点「稍后再说」后该版本不再打扰。

#### 版本源

版本信息取自 `BuildConfig.UPDATE_MANIFEST_URL`，可用 `local.properties` 覆盖（多个源用 `;` 分隔，按顺序尝试）：

```properties
UPDATE_MANIFEST_URL=https://gitee.com/junjie2048/whisper-type/raw/master/update.json;https://gitee.com/api/v5/repos/junjie2048/whisper-type/releases/latest
```

第一源是仓库里的静态 `update.json`（raw 直链，不占 API 配额）；
第二源是发行版 API 兜底。**不要只配 API**：Gitee 匿名接口限额 60 次/小时/IP，
超限返回 `403 Rate Limit Exceeded`，客户端会静默拿不到版本号，表现为「发了新版但老用户不提示更新」。
每发一版都必须把 `build/update.json` 提交进 master（`release.sh` 会生成草案并打印命令）。

完整流程与常见问题见 [docs/UPDATE.md](docs/UPDATE.md)。

## 已知边界

- 读屏依赖无障碍树。微信/QQ 等主流聊天应用可用；部分自绘界面（如游戏、Flutter 强绘制页）拿不到文字。
- 键盘为英文/符号布局 + Rime 中文引擎（全拼 / 双拼 / 五笔），中文也可以只用建议卡片或系统语音输入完成。Rime 集成细节见 [docs/RIME-INTEGRATION.md](docs/RIME-INTEGRATION.md)。
- 账号密码/Key 明文存于应用私有 SharedPreferences，建议后续接入 EncryptedSharedPreferences。
- WorkBuddy/豆包的余额接口未公开，卡片显示本地统计；如你有可用接口，把 Base URL 指到带 `/user/balance` 的服务即可自动读取。
