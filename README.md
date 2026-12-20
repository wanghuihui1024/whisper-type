<h1 align="center">轻语输入法 · Ailme</h1>

<p align="center">读懂当前对话的 Android AI 输入法<br/>
读屏理解上下文 → 大模型生成多条回复 → 点选直接上屏</p>

<p align="center">
  <a href="https://github.com/wanghuihui1024/whisper-type/releases"><img src="https://img.shields.io/badge/Download-APK%20v1.3.2-2b6cff" alt="下载 APK"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3ddc84" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-2.x-7f52ff" alt="Kotlin">
  <img src="https://img.shields.io/badge/Rime-engine-1a73e8" alt="Rime 拼写引擎">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue" alt="GPL-3.0"></a>
</p>

<p align="center">
  <img src="preview/kb_letters_zh.png" width="230" alt="键盘与候选栏">
  <img src="preview/main_now.png" width="230" alt="首页：启用状态与多模型账号">
  <img src="preview/kb_emoji.png" width="230" alt="表情面板">
</p>

> An Android IME that reads the conversation on screen, asks your own LLM for several replies, and types the one you tap. Also a full Chinese keyboard (Rime: pinyin / double pinyin / Wubi), voice input with clean-up, and six skins.

Android AI 输入法：读屏理解当前对话 → 大模型生成多条回复 → 点选直接上屏。
默认显示全键盘，点顶部操作行的「生成回复」展开竖排回复卡片；卡片模式下点「切回键盘」返回打字。

**下载**：最新安装包见 [GitHub Releases](https://github.com/wanghuihui1024/whisper-type/releases) /
[Gitee Releases](https://gitee.com/junjie2048/whisper-type/releases)；源码同步托管在
[GitHub](https://github.com/wanghuihui1024/whisper-type) 与 [Gitee](https://gitee.com/junjie2048/whisper-type)。

许可证：[GPL-3.0](LICENSE)。本项目内置的 `liblibrime_jni.so` 由 Trime 构建、含 GPL-3.0 代码，
第三方组件与词库的许可情况见 [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md)。

## 功能

| 能力 | 说明 |
| --- | --- |
| AI 回复建议 | 键盘弹出后自动读屏生成（可在首页关闭），点「生成回复」展开竖排整行卡片（2–4 条，默认 3 条），点一下整句插入输入框；长按可复制，或让 AI 改写（更短 / 更正式 / 换个说法） |
| 两种输入形态 | 键盘模式直接打字；点「生成回复」切到建议卡片，卡片模式点「切回键盘」返回。生成中显示进度，也可点「换一批」重新生成 |
| 读屏理解上下文 | 无障碍服务按屏幕顺序取当前界面文字，自动定位聊天列表容器，过滤时间/按钮等噪声；微信 8.0.52+ 对无障碍隐藏界面文字时，Android 11+ 会自动用系统截图 + 本地 ML Kit OCR 兜底（截图只在本机识别，不上传） |
| 多账号 | 共 21 个通道类型：内置「默认 AI」（智谱 GLM Flash，带内置额度）与免 Key 的「试用 AI」（公共通道、限速）；另有智谱、DeepSeek、豆包（火山方舟）、通义、Kimi、MiniMax、混元、文心、星火、阶跃、硅基流动、魔搭、OpenRouter、Groq、OpenAI、Gemini、Ollama、WorkBuddy、自定义（OpenAI 兼容），可同时配置多个、随时切换 |
| 模型目录 | 按「默认 / 国内 / 海外 / 聚合·本地 / 自定义」分组，免费档有标签和筛选；装好即有默认通道，模型名、Base URL、语音模型都可改 |
| 账号信息 | DeepSeek 走 `/user/balance`、OpenRouter 走 `/credits`，自定义端点兼容 `/me`（`username`/`balance`/`points` 等字段）；其余服务显示本地调用次数与模型名（官方未开放余额接口） |
| 生成控制 | 建议条数 2–4、语气（自然/简洁/热情/幽默）、「显示键盘时自动生成」开关；另有上屏后联想（3–6 条，会记住选词习惯） |
| AI 边打边补全 | 打拼音时停顿约 0.6 秒，按已上屏的前文让 AI 接一句，作为候选行最左边的 `✨` 格，点一下补上；输入框是空的时用读屏拿到的屏幕文字兜底；两次请求至少隔 4 秒（公共试用通道 45 秒，它限流），拿不到结果会显示 `✨ 通道忙`；默认关（会花 token），设置里可开 |
| 语音输入 | 「语音转文字」录音上屏；**可选在线识别或默认本机离线识别（SenseVoice-small，中文简体、自带标点，录音不上传、无需账号；也可切到在线识别）**；识别语言可选自动/普通话/粤语/英语/日语/韩语；说完自动整理标点，并给出同音错字纠错候选；设置里可开启整段翻译（英语/日语/韩语/繁体中文）；支持「换行 / 空格 / 清空输入框 / 撤销」等语音指令 |
| 问一下 AI | 工具面板里的多轮问答，支持流式输出、相册附图提问、思考过程开关；回答可直接插入输入框；对话记忆 30 分钟无互动自动过期，最多保留约 6 轮 |
| 编辑工具 | 剪贴板历史（仅内存、退出即清，可置顶/删除）、全选/复制/粘贴/清空/光标左右移动/撤销；选中文字可让 AI 润色、缩短、扩写或改成正式语气 |
| 自定义短语 | 设置里按「编码 + 空格 + 文本」批量配置，输入编码即出候选 |
| 隐私 | 聊天上下文只在生成时发给你配置的服务商；联想/候选词与「问一下 AI」的多轮记忆保存在本机（对话记忆 30 分钟过期）；剪贴板历史和语音录音不落盘（录音识别完即丢弃）；切到离线语音引擎后转写全程在本机完成。详见应用内「隐私」说明 |
| 设置入口 | 键盘顶部操作行的 `⚙` 随时进设置（模型、语音、手写、输入方案、外观、联想、按键反馈等）；长按顶部模型名也能进 |
| 中文输入（全拼 / 双拼 / 五笔） | ✅ 内置 Rime 引擎，共 14 个方案：全拼（26 键）、双拼 8 种（自然码、搜狗、紫光、小鹤、微软、智能ABC、拼音加加、四通）、五笔 3 种（86、98、五笔·拼音混输），以及九宫格拼音、九宫格五笔；**设置页「输入方案」按类型分组、可折叠**，键盘顶部有候选栏，`中/英` 键切换中英，长按 `中/英` 键换方案 |
| 键盘布局 | ✅ 全键盘 / 九宫格拼音 / 九宫格五笔（设置 → 键盘布局；选九宫格自动切到对应 Rime 方案，切回全键盘恢复原方案） |
| 表情 | ✅ 字母页底行 `😊` 直达表情页，三行常用表情点一下上屏；「🔍 搜表情」按拼音 / 英文 / 中文别名匹配（xiao、heart、笑 都行），搜索页内嵌字母键盘可直接输入，选中即上屏并回到表情网格；退格按整颗 emoji 删，肤色、键帽、家庭组合不会删出半个 |
| 皮肤 / 明暗 | ✅ 6 款皮肤（晴空、墨玉、青竹、暖沙，液态玻璃分「流光」「透明」两款子皮肤），每款自带白天 + 夜间两套配色；明暗可选「跟随系统 / 白天 / 夜间」，切换即时生效 |
| 手写输入 | ✅ 优先走百度手写 OCR（设置 → 手写输入填 API Key / Secret Key）；没填百度 Key 时复用当前智谱通道的 Key 走视觉模型识别；两条都没有则不可用 |
| 按键反馈 | ✅ 按键音（多种音色）与震动各自独立开关，强度滑条当场试听/感受，拖到 0 即关闭 |
| 首次引导 | ✅ 装好后第一次打开应用，4 张可左右滑动的图讲清「能干什么 / 怎么开始打字」，最后一张是「开始使用」；看过一次不再出现 |
| 版本更新 | ✅ 键盘每次弹出 / 主界面回前台时静默检查（实时，不节流），有新版先在键盘顶部出更新条，点击进主界面弹窗；应用内下载，校验 sha256 与安装包签名后拉起系统安装器；设置页可看当前版本、手动检查 |

### 离线语音转文字

设置 → 语音输入 → 「语音识别引擎」切到「离线识别」，第一次点模型行下载约 160MB 的 Whisper base int8（sherpa-onnx 推理库随 APK 安装，支持断点续传与 SHA-256 校验）。下载完成后断网也能按麦克风说话：录音按停顿切段，本机转写后逐段上屏，录音不保存也不上传。切回在线引擎不需要删模型；离线时 AI 纠错 / 翻译 / 备选因为没有走网络服务商，会自动跳过。

模型来自 [sherpa-onnx 官方 Whisper base](https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base)，国内下载走 hf-mirror 镜像；这套「本地模型 + 静音过滤 + 说完上屏」的思路参考了 [handy](https://github.com/cjpais/handy)。

## 安装（Android 8.0+）

1. 安装 release APK（约 91 MB，含中文词库与离线 OCR 模型；debug 包约 95 MB）。
2. 打开「轻语输入法」→ 点「去开启」→ 系统设置里启用「轻语输入法 · AI 回复」。
3. 点「去授权」→ 无障碍里启用「轻语 · 屏幕内容读取」。
4. 默认通道已配好：内置「默认 AI」（有内置额度时直接可用）和免 Key 的「试用 AI」（公共通道，可能限速/失效）。想换模型去「设置 → 模型服务商」挑一家填 Key，在「设置 → 当前模型」里切换。
5. 在任意输入框切换到「轻语输入法」，打开聊天窗口：键盘弹出后会自动生成建议，点「生成回复」查看卡片。QQ 等应用可直接读屏；微信 8.0.52+ 若读不到文字，Android 11+ 会自动截图 OCR 兜底（首次可能需要按提示重开一次无障碍）。

## 账号配置参考

| 服务 | Base URL | 模型 | 备注 |
| --- | --- | --- | --- |
| 默认 AI（智谱） | `https://open.bigmodel.cn/api/paas/v4` | `glm-4-flash` | 内置额度；语音识别默认 `glm-asr`，可在设置里改 |
| DeepSeek | `https://api.deepseek.com` | `deepseek-chat` | 支持余额查询（`/user/balance`） |
| 豆包 · 火山方舟 | `https://ark.cn-beijing.volces.com/api/v3` | `ep-xxxxxxxx` 或 `doubao-1.5-pro-32k-250115` | 需在方舟控制台开通接入点 |
| 硅基流动 | `https://api.siliconflow.cn/v1` | `Qwen/Qwen3-8B` | 语音识别默认 XingChenASR，部分模型免费 |
| WorkBuddy | 仅企业开放平台提供 | 控制台给出的 model ID | 个人版不对外提供 API Key；个人使用请选 DeepSeek / 智谱 / 豆包等 |
| 自定义 | 任意 | 任意 | 中转站 / 本地 Ollama 反代 |

> Base URL 填到版本号为止（`/v1`、`/api/v3`），应用自动拼 `/chat/completions`。
> 账号卡片上的余额来自 `GET {base}/user/balance`（DeepSeek）或 `/credits`（OpenRouter）；
> 自定义端点也兼容 `/me` 返回 `username` / `balance` / `points` 等字段。

## 代码结构

```
app/src/main/java/com/aiime/keyboard/
├── MainActivity.kt              首页：启用状态 / 账号卡片 / 偏好
├── OnboardingActivity.kt        首次启动引导：4 张可滑动的功能图 + 开始使用
├── SettingsActivity.kt          设置：模型、语音、手写、方案、外观、联想、反馈等
├── VendorPickerActivity.kt      模型服务商目录（21 个通道类型，分组 + 免费标签）
├── ProviderEditActivity.kt      账号编辑 + 连接测试
├── ImagePickActivity.kt         问 AI 附图：相册选图中转
├── ProcessTextActivity.kt       系统分享文本入口
├── UpgradeReceiver.kt           安装完成后的升级处理
├── ime/AiImeService.kt          输入法服务：键盘绘制、回复卡片、语音、手写、工具面板
├── ime/SecureInput.kt           安全输入判定（密码框 / 银行支付包名），纯函数便于单测
├── ime/SuggestionController.kt  建议卡片区：请求编排、占位/配置卡片渲染、就地改写
├── ime/HandwritingPanel.kt      手写面板：画布、撤销/清空/识别、与键盘层互斥
├── ime/AskPanel.kt              问 AI 面板：内嵌输入框、附图、思考/回答区与流式渲染
├── ime/AskImageHolder.kt        两个提问面板共用的附图状态：选图、归属、草稿恢复、移除
├── ime/ClipboardPanel.kt        剪贴板面板：历史卡片列表、点按粘贴、长按置顶/删除
├── ime/EditToolsPanel.kt        编辑工具面板：问一下 AI、基础编辑六键、AI 改写四键
├── ime/AskStreamPanel.kt        问 AI 的流式回答面板：思考折叠、正文流式、插入/关闭
├── ime/CandidateBar.kt          候选栏：编码行/候选行/翻页/展开网格，与状态层的叠层互换
├── ime/VoiceController.kt       语音输入：录音分段识别、边说边出字、纠错候选与标点整理
├── ime/KeyboardView.kt          键面绘制与键位触摸：键帽装配、按下即出字、长按清空/锁大写、空格拖光标
├── ime/CommitLearner.kt         上屏学习状态机：哪些词值得学、前文与空格标记、学出「前一词 → 本次词」
├── ime/KeyboardLayouts.kt       各页键位数据（字母/九宫格/5 页符号/表情/表情搜索）
├── ime/DeleteUnit.kt            退格单位：emoji 组合按整颗算，不删出半个代理对
├── ime/EmojiQuery.kt            表情搜索词规则：只收文字数字、上限 20、退格删一个
├── ime/SpacePolicy.kt           空格键该干什么：攒着待处理 / 中文组合态选首候选 / 直接打空格
├── ime/DeleteStreak.kt          「长按 ⌫ 可清空」提示判定：1.5 秒内连删 6 下，只提示一次
├── ime/HintGeometry.kt          引导气泡摆位：居中挂按钮下方、贴边夹回、三角跟随按钮中心
├── ime/SmartCompose.kt          AI 边打边补全：停顿触发、节流、丢弃过期结果、结果清洗
├── ime/ImePanel.kt              面板抽屉：开合动画、高度两档（贴内容/铺满）、淡出底图、统一对话框
├── ime/CandidateGrid.kt         候选网格：整屏候选、翻页（先铺加载态再取字）、点选回调
├── ime/UpdateBar.kt             版本更新条：静默检查节流、渲染新版本信息、跳转更新页
├── ime/TextOps.kt               文本操作：全选/复制/粘贴/整段替换，尾部校验抽成纯函数 TextPatch
├── ime/AccessGate.kt            无障碍权限引导：首启询问、主动引导、开完确认、待询问期间压住自动生成
├── ime/StatusRail.kt            顶部两行状态：读到什么内容（含各种读不到的原因）、三帧模型轮播
├── context/ScreenReaderService.kt   无障碍服务（仅键盘可见时采集）
├── context/ScreenTextExtractor.kt   无障碍树 / OCR 结果 → 文本行（含噪声过滤）
├── context/ScreenOcr.kt             截图 + 本地 ML Kit OCR 兜底（微信等屏蔽读屏的应用）
├── context/ScreenContext.kt         上下文数据 + 内存单例
├── ai/AiClient.kt               OpenAI 兼容 HTTP 客户端 + 余额解析
├── ai/StreamReader.kt           SSE 逐帧解码（思考/正文累积、先想后答切分）
├── ai/ReplyEngine.kt            回复 / 翻译 / 改写提示词构建与 JSON 解析
├── ai/AsrClient.kt              语音识别（ASR）客户端
├── ai/VoiceRecorder.kt          录音与波形反馈
├── ai/BaiduOcr.kt               百度手写 OCR
├── ai/ZhipuVisionOcr.kt         智谱视觉模型手写识别兜底
├── ai/PredictEngine.kt          上屏后联想
├── ai/AiMemory.kt               「问一下 AI」多轮记忆（30 分钟过期、有轮数上限）
├── ai/AccountCache.kt           账号余额 / 用户名缓存
├── data/Prefs.kt                账号 / 偏好存储（SharedPreferences）
├── data/Provider.kt             服务商类型、默认地址、分组与余额路径
├── data/UsageStats.kt           本地调用次数 / token 统计
├── data/CandidateMemory.kt      候选词学习（落盘）
├── data/PredictMemory.kt        联想词学习（落盘）
├── data/ClipHistory.kt          剪贴板历史（仅内存，退出即清）
├── data/PhraseStore.kt          自定义短语
├── data/Updater.kt              版本检查 / 下载 / sha256 + 签名校验 / 拉起安装器
├── data/BackupCrypto.kt         备份信封加解密（PBKDF2 + AES/GCM + Base64，纯 JVM）
├── rime/RimeEngine.kt           Rime 引擎封装、方案切换、九宫格联动
├── theme/Skin.kt                皮肤取色表：6 款皮肤（含液态玻璃 2 款子皮肤）× 白天/夜间
├── theme/SkinManager.kt         皮肤 + 明暗模式解析、变更通知（AppCompat 夜间模式同步）
├── theme/SkinDrawables.kt       按皮肤现画键盘背景（按键 / 胶囊 / 卡片 / 圆角底板）
├── ui/UpdatePrompt.kt           新版本弹窗 + 下载进度
├── ui/ChipPool.kt               候选 chip 复用池与样式（拼音候选 / 联想 / 短语）
├── ui/SnapPager.kt              整页吸附的横向容器（引导页翻页用，无额外依赖）
├── ui/FormUi.kt                 表单行组件
├── ui/HandwritingView.kt         手写画板
├── ui/LangKeyView.kt            中/英键（长按弹出方案列表）
├── ui/KeySounds.kt              按键音色
├── ui/KeyFeedback.kt           按键声音 / 震动反馈
└── ui/WebLink.kt / CjkFont.kt / SwapHost.kt
```

## 皮肤与明暗

设置 → 外观：

- **明暗模式**：跟随系统 / 白天 / 夜间。选白天或夜间会覆盖系统深浅色（`AppCompatDelegate`），设置页、键盘一起变。
- **皮肤**：晴空（白底 + 标准蓝）、墨玉（纸感暖白 + 琥珀）、青竹（淡青绿 + 墨绿）、暖沙（米色 + 陶土橙），以及「液态玻璃」一组两款子皮肤——**流光**（雾面玻璃底板 + 流动光斑，键帽半透明带顶缘高光）、**透明**（真透明玻璃：底板和键帽都是半透的白纱，底下的应用整块透上来，越往上越清，键帽几乎无边框、靠浅投影浮起来，顶边一条亮线勾边）。每款都有白天、夜间两套配色，选择器里能用当前模式的配色预览，并显示当前选中是哪一款子皮肤。
- 液态玻璃不是贴图：`Skin.family` 让同组皮肤在选择器里归到「液态玻璃 · 2 款子皮肤」下面；底板由 `SkinDrawables.GlassBackdropDrawable` 现画——流光是「纯色 + 四团径向渐变光斑 + 顶部高光」，透明是「半透白纱 + 顶部更透的竖向渐变」，键帽是上亮下暗的渐变 + 浅描边。两种都不依赖系统实时模糊（这台机器 `supports_background_blur` 为空），老机器也不会掉帧。
- **输入法窗口必须是透明主题**（`Theme.AiIme.Ime`，见 `themes.xml`）：输入法原来复用 `Theme.AiIme`，其中 `windowBackground` 是不透明的 `@color/surface`，于是键盘里画多透的底板都叠在一层白纸上——「透明」皮肤曾经怎么降 alpha 都还是乳白，就是被这层白挡住。窗口透明后，皮肤的 alpha 才真的能透出底下的应用。
- 键盘所有颜色都从 `SkinManager.palette()` 取，不再读 `R.color.*`；换肤时输入法整块重建，候选栏、回复卡片、各面板一起换色。

## 调试

见 [DEBUG.md](DEBUG.md)（命令行）、[IDEA-DEBUG.md](IDEA-DEBUG.md)（IDEA Ultimate 断点）、[NO-CABLE-DEBUG.md](NO-CABLE-DEBUG.md)（没有数据线：无线调试 / 模拟器）。命令行版包含：adb 一条命令启用输入法/无障碍、`adb logcat -s AiIme` 日志埋点、Android Studio 断点位置、本地 mock 接口（`tools/mock_server.py`，不消耗额度）、常见故障排查表。

服务商接入细节见 [docs/AI-PROVIDERS.md](docs/AI-PROVIDERS.md)，Rime 集成见 [docs/RIME-INTEGRATION.md](docs/RIME-INTEGRATION.md)。

## 构建

```bash
./gradlew assembleDebug      # 产物 app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # 产物 app/build/outputs/apk/release/app-release.apk
```

签名：`keystore/aiime-release.jks` + `local.properties` 里的 `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_PASSWORD`。
debug 和 release **用同一张证书**，手机上才能用 debug 包验证「下载新版本 → 覆盖安装」。
keystore 和密码都不入库，**必须单独备份**——丢了就再也发不出能覆盖安装的新版本。
keystore 缺失时编译会退回 debug 签名（仍能编译，但别拿去发布）。

环境：JDK 17、Android SDK 34（minSdk 26 / Android 8.0）、Gradle 8.9（wrapper 已带）。
release 只打包 `arm64-v8a` 与 `armeabi-v7a`（x86/x86_64 仅模拟器调试用）。

### 发版要给老用户推更新

一条命令：

```bash
bash release.sh -m "新增功能A；修复问题B"   # 编译 + 算 sha256 + 生成发行版说明（条目用「；」分隔）
bash release.sh -m "..." --publish         # 再自动建 Release 并上传附件（需 GITEE_TOKEN）
```

发版前只改 `app/build.gradle.kts` 的 `versionCode`（必须 +1）和 `versionName`，客户端靠这两个值判断要不要提示。更新说明用「；」分隔条目（一个功能点一条，不要写成一句），弹窗里会逐条编号显示。

更新链路：键盘每次弹出 / 主界面回前台时静默检查（实时，不节流）→ 有新版本在键盘顶部出「有新版本 vX 可用 · 去更新」→ 点击进主界面弹窗 → 下载 → **校验 sha256 与签名证书** → 拉起系统安装器。用户点「稍后再说」后该版本不再打扰。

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

- 读屏依赖无障碍树。QQ 等主流聊天应用可用；微信 8.0.52+ 会把界面文字对无障碍隐藏，Android 11+ 由截图 OCR 兜底（需要系统授予无障碍截图能力，失败时按提示关闭再重开无障碍）；部分自绘界面（如游戏、Flutter 强绘制页）仍可能拿不到文字。
- 键盘为英文/符号布局 + Rime 中文引擎（全拼 / 双拼 / 五笔 / 九宫格），中文也可以只用建议卡片或系统语音输入完成。Rime 集成细节见 [docs/RIME-INTEGRATION.md](docs/RIME-INTEGRATION.md)。
- 账号密码/Key 走 `SecurePrefs`（Keystore 主密钥 + EncryptedSharedPreferences，AES-SIV 键名 / AES-GCM 值），旧的明文文件首次读取时自动迁移并清空；个别 ROM 的 Keystore 不可用时退回明文，功能不受影响，日志里会记一行原因。备份文件本身用口令派生的密钥（PBKDF2 + AES-GCM）加密，导出和导入都要输同一密码。
- 余额查询仅 DeepSeek（`/user/balance`）、OpenRouter（`/credits`）与兼容 `/me` 的自定义端点支持；豆包、WorkBuddy 等官方未开放余额接口，卡片显示本地调用统计。如你有可用接口，把 Base URL 指到带余额路径的服务即可自动读取。
- 「问一下 AI」的多轮记忆与联想/候选词学习会保存在本机（对话记忆 30 分钟过期、最多约 6 轮）；剪贴板历史只在内存、退出即清。
