# Rime 集成方案（全拼 / 双拼 / 五笔）

> 目标：在现有「AI 建议 + 英文键盘」基础上，加一套真正可用的中文输入引擎，一套引擎同时覆盖全拼、双拼、五笔，用 Rime schema 切换。
> 现状：`AiImeService` 只有 QWERTY + 符号页，`commitText` 直接上屏字母，无组合输入、无候选栏。

## 0. 功能状态（2026-12-01 已落地）

| 功能 | 状态 | 说明 |
| --- | --- | --- |
| 英文/符号键盘 | ✅ | QWERTY、符号页、Shift、连删、发送键 |
| AI 建议卡片上屏 | ✅ | 竖排卡片，点击整句 `commitText` |
| 中文引擎（librime） | ✅ | `liblibrime_jni.so` 三 ABI + `assets/rime` 词库，首启解压部署 |
| 全拼 | ✅ | `luna_pinyin`，`nihao` → 你好 |
| 双拼 6 方案 | ✅ | 自然码/小鹤/微软/智能ABC/拼音加加/四通，全部自测通过 |
| 五笔 | ✅ | `wubi86`，`wqvb` → 你好 |
| 候选栏 / 组合串 / 方案切换 | ✅ | 键盘上方一行候选；长按 `中/英` 弹方案列表 |

自测（debug 包启动即跑）：`adb logcat -s AiIme | grep selftest`，7 个方案全部 PASS。

## 1. 结论先行

| 项 | 选择 | 理由 |
| --- | --- | --- |
| 引擎 | librime（C++，BSD-3-Clause） | 一份引擎覆盖音码/形码，schema 换即换输入法 |
| JNI | **自建 thin wrapper**（约 300 行 C++） | trime 的 `librime_jni` 是 GPL-3.0，直接搬会传染整个 App |
| 部署形态 | 预编译 `librime.so` 入库 `jniLibs/`，CMake 只编 JNI 薄壳 | 避免每次全量编 librime（含 Boost）
| 词库 | `luna_pinyin`（全拼）+ 6 种双拼 schema + `wubi86`（五笔） | 全部随包内置，运行时切换，见 3.3 |
| 切换粒度 | 全局默认 schema + 键盘内长按「中/英」快速切换 | 与现有 UI 不冲突 |

**关键取舍**：不要 fork Trime。Trime 是完整输入法前端（GPL-3.0，含主题/键盘/引擎全套），接入成本高于收益；只取 librime 的 C API。

## 2. 架构

```
AiImeService (IME)
 ├─ KeyboardView (现有 renderKeyboard/onKey)
 │    └─ CandidateBar  ← 新增：preedit + 候选 + 翻页
 ├─ RimeEngine (新增，app/src/main/java/com/aiime/keyboard/rime/)
 │    ├─ RimeBridge      JNI 声明 + System.loadLibrary("rime_jni")
 │    ├─ RimeSession     生命周期 / deploy / 线程约束
 │    └─ RimeSchema      全拼/双拼/五笔 元数据映射
 └─ assets/rime/         schema + 码表 + opencc（首启解压到 filesDir）
```

数据目录约定（必须写用户目录，否则无法 deploy）：

```
filesDir/rime/shared/   ← 从 assets 解压，只读语义（升级时按版本号覆盖）
filesDir/rime/user/     ← *.userdb / user.yaml，可写，备份/清除的对象
```

## 3. 依赖与构建

### 3.1 原生库

| 依赖 | 来源 | 产物 |
| --- | --- | --- |
| librime + 依赖（yaml-cpp / leveldb / marisa / opencc / snappy / boost） | 自建 CI 或 `in-put/trime-prebuilt` 的 `prebuilt.zip` | `librime.so`（静态链接依赖，单文件） |
| JNI 薄壳 | 本项目 `app/src/main/cpp/` | `librime_jni.so` |

构建命令（Windows + NDK）：

```bash
# 取预编译（含 include/ lib/ opencc/）
# 或自行编译：
python make.py build --arch arm64-v8a --min-api 26
```

`app/build.gradle.kts` 增量：

```kotlin
android {
    ndkVersion = "27.0.12077973"
    defaultConfig {
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_shared" } }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }  // 先砍 x86，模拟器单独开
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    // 词库体积大，release 用 ABI split
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a"); isUniversalApk = false } }
}
```

JNI 只依赖 librime 的 `rime_api.h`，链接预编译的 `librime.so`：

```cmake
add_library(rime_jni SHARED rime_jni.cpp)
target_include_directories(rime_jni PRIVATE ${CMAKE_SOURCE_DIR}/../../../../libs/librime/include)
target_link_libraries(rime_jni PRIVATE ${CMAKE_SOURCE_DIR}/../../../../libs/librime/${ANDROID_ABI}/librime.so log)
```

### 3.2 词库（assets/rime）

| 文件 | 用途 | 体积（实测为准） |
| --- | --- | --- |
| `default.yaml` | schema_list、page_size、menu | <10 KB |
| `luna_pinyin.schema.yaml` + `luna_pinyin.dict.yaml` | 全拼，同时是全部双拼的公共词库 | ~6–8 MB |
| `double_pinyin*.schema.yaml` | 6 种双拼键位（见 3.3），共用 luna 词库，单个 3 KB | ~20 KB |
| `wubi86.schema.yaml` + `wubi86.dict.yaml` | 五笔 86 | ~1.5 MB |
| `opencc/*.ocd2` | 简繁（可选） | ~10 MB（不要可删） |
| `essay.txt` | 语言模型/联想（可选） | ~6 MB（不要可删） |

注意：每个词库仓库 LICENSE 不同。rime-double-pinyin / rime-wubi 为 GPL-3.0，`luna_pinyin` 属 rime-prelude（Apache-2.0，词表另有声明）。内置前逐个核对并在「关于」页附来源。

**补热词**：新 App / 品牌 / 网络词统一写在 `tools/hotwords.txt`（词、拼音、权重三列），
跑 `python tools/apply_hotwords.py` 并入 `luna_pinyin.dict.yaml`，再把 `RimeEngine.ASSET_VERSION` 加 1。
词库主体来自旧词典 + rime-ice，新词收得不全（典型：`dsiedi` 只有「动车帝」没有「懂车帝」），
而 `librime 打分 = Σln(词权重) − 13.82×词数`——权重 100 的词是负分，2+1 分词的普通词稳赢，
所以品牌词必须提到 1e6 以上才可能出现在候选首屏。

**补行业词**：各行业常用词写在 `tools/industry_words.txt`（同样三列，`#` 分节标注行业），
`apply_hotwords.py` 会一并写进 `luna_pinyin.dict.yaml` 的行业块，两个词表各管一段、互不覆盖。
覆盖 40+ 行业（金融证券、财会法律、医疗医药、制造质量、能源电力、化工材料、建筑地产、
物流供应链、零售电商、传媒广告、旅游酒店、政务军工、环保双碳、游戏电竞……）。
覆盖统计的经验是：行业词大多**库里已有、但权重太低**（1147 条里 1032 条已收录，
其中 193 条权重 <1e3），被同音日常词一顶就消失，所以重点是提权而不是堆词。
权重规则：三字及以上 1e6；两字只给 5e4，因为两字专业词大量与日常词同音（官网/钟表/大巴/医嘱/计量），
给到 1e6 会翻转 165 个高频词，5e4 足够进首选又不至于把日常词挤下去。
两字词里还有 7 个例外被压到 3e4——车床/车窗、绿电/旅店、乙烯/依稀、司仪/肆意、厨电/触电、
钣金/搬进、样衣/洋溢，这类同音里日常词更常用，行业词排在第二行更合适；
再遇到类似情况，直接改 `industry_words.txt` 里那一行的权重，并同步改词库同一行（脚本只升不降）。
拼音不要手敲——用 `python tools/fill_pinyin.py` 按词库切分回填（多音字靠上下文判，
如 并购重组=chong zu、模具=mu ju、给排水=ji pai shui）；判错时写进 `tools/pinyin_overrides.txt` 覆盖。
加完同样要 `ASSET_VERSION += 1`，否则设备上还是旧词库。

### 3.3 双拼方案清单（Rime 官方 6 种 + 搜狗说明）

| 名称 | schema_id | 键位特征 |
| --- | --- | --- |
| 自然码双拼 | `double_pinyin` | 最通用，搜狗/QQ 双拼的实际基准 |
| 小鹤双拼 | `double_pinyin_flypy` | 音形码生态，`ing→k`、`iang→l` |
| 微软双拼 | `double_pinyin_mspy` | Windows 内置键位，`zh/ch/sh` 用 `v/i/u` |
| 智能ABC双拼 | `double_pinyin_abc` | 老用户习惯，零声母处理不同 |
| 拼音加加双拼 | `double_pinyin_pyjj` | 加加输入法键位 |
| 四通双拼 | `double_pinyin_st` | 四通打字机键位（冷门，可选装） |
| 搜狗双拼 | 无官方 schema | 键位与自然码基本一致（差异在 `ü`与零声母），**用 `double_pinyin` 顶替**；若需逐键一致，需自建一份 `double_pinyin_sogou.schema.yaml`（改 `speller/algebra` 的 6–8 条规则） |

实现要点：双拼不需要写任何 Kotlin 映射表。`speller/algebra` 把每个双拼键序列展开成拼音音节，引擎照常查 luna 词库；我们只负责在设置页切换 `schemaId`。因此"加一种双拼"= 放一个 yaml + 枚举加一行，无编译期成本。


## 4. 目录改造清单

### 4.1 新增

| 路径 | 内容 | 关键点 |
| --- | --- | --- |
| `app/src/main/cpp/CMakeLists.txt` | JNI 构建脚本 | 只编薄壳 |
| `app/src/main/cpp/rime_jni.cpp` | 11 个 native 方法实现 | `RimeSetup` → `RimeInitialize` → `RimeStartMaintenance` |
| `app/src/main/java/com/aiime/keyboard/rime/RimeBridge.kt` | `external fun` 声明 + 加载库 | 全部 `private external`，仅 RimeSession 可见 |
| `.../rime/RimeSession.kt` | 单例：deploy、processKey、候选、schema | 所有调用串到单线程 `HandlerThread`，避免 librime 非线程安全 |
| `.../rime/RimeSchema.kt` | 枚举 8 项：`QUANPIN("luna_pinyin","全拼")`、`SHUANGPIN_ZRM("double_pinyin","自然码")`、`SHUANGPIN_FLYPY("double_pinyin_flypy","小鹤")`、`SHUANGPIN_MSPY("double_pinyin_mspy","微软")`、`SHUANGPIN_ABC("double_pinyin_abc","智能ABC")`、`SHUANGPIN_PYJJ("double_pinyin_pyjj","拼音加加")`、`SHUANGPIN_ST("double_pinyin_st","四通")`、`WUBI86("wubi86","五笔86")` | 存 schemaId 到 Prefs；搜狗双拼复用 `double_pinyin` |
| `.../rime/RimeAssets.kt` | assets → filesDir 解压，按 `version.txt` 比对 | 首启一次性，带进度回调 |
| `.../ui/CandidateBar.kt` | 候选栏 View（可复用 `bg_pill_soft`、`bg_chip`） | 高度 34dp，横向滚动 + `‹ ›` 翻页 |
| `res/layout/view_candidate_bar.xml` | 候选栏布局 | 插在 `view_keyboard.xml` 的 `keyboardPane` 之上 |
| `assets/rime/**` | 词库与配置 | 见 3.2 |
| `libs/librime/**` | 预编译头与 so（不打进 APK，仅构建期） | `.gitignore` 里按需决定是否入库 |

### 4.2 修改

| 路径 | 改动 |
| --- | --- |
| `ime/AiImeService.kt` | ① `onCreate` 初始化 `RimeSession`（异步 deploy）；② `onKey(Text)` 改为喂 `processKey`；③ 新增 `renderPreeditAndCandidates()`；④ `onFinishInputView` 清组合态（`clearComposition`）；⑤ 中文模式下 `⇧` 变 `中/英` |
| `ime/AiImeService.kt` 的 `letterRows()` | 新增第 5 行（候选栏上方）「中/英」「，」「空格」「。」「发送」保持不变；`123` 旁加 `拼` 切 schema |
| `data/Prefs.kt` | 新增 `schemaId`（默认 `luna_pinyin`）、`chineseMode`、`rimeDeployedVersion` |
| `SettingsActivity.kt` | 「输入方案」分组：全拼 / 双拼（自然码·搜狗 / 小鹤 / 微软 / 智能ABC / 拼音加加 / 四通）/ 五笔86，附「重建词库」按钮 |
| `values/strings.xml` | `ime_schema_*`、`candidate_more` 等 |
| `README.md` | 「已知边界」第二条改为：已内置 Rime 引擎，支持全拼/双拼/五笔 |
| `app/build.gradle.kts` | ndkVersion / abiFilters / externalNativeBuild / splits（见 3.1） |

### 4.3 不动的部分

- `context/*` 读屏、`ai/*` 生成、账号体系：与输入引擎解耦，不涉及。
- 建议卡片仍走 `commitText` 整句上屏，与组合输入互不干扰。

## 5. 关键实现要点

### 5.1 JNI 接口（薄壳暴露给 Kotlin 的全部能力）

```kotlin
// rime/RimeBridge.kt
internal object RimeBridge {
    init { System.loadLibrary("rime_jni") }
    external fun init(sharedDir: String, userDir: String, logDir: String): Boolean
    external fun destroy()
    external fun processKey(keycode: Int, mask: Int): Boolean
    external fun getCommit(): String?          // 上屏文本
    external fun getPreedit(): String?         // 组合串（带光标位置可忽略）
    external fun getCandidates(limit: Int): Array<String>
    external fun selectCandidate(index: Int): Boolean
    external fun setOption(name: String, on: Boolean)
    external fun getOption(name: String): Boolean   // ascii_mode / full_shape / simplification
    external fun selectSchema(id: String): Boolean
    external fun schemaList(): Array<String>
    external fun deploy(): Boolean
}
```

C++ 侧对应 `RimeProcessKey` / `RimeGetCommit` / `RimeFreeCommit` / `RimeGetContext`（取 `composition.preedit` 与 `menu.candidates`）/ `RimeSelectCandidate` / `RimeSetOption` / `RimeSelectSchema` / `RimeDeploy`。注意每次 `getCommit` 后必须 `RimeFreeCommit`，否则内存泄漏。

### 5.2 输入流

```
Text("n") → keycode('n') → RimeBridge.processKey
  ├─ commit != ""  → ic.commitText(commit)   // 选词/整句上屏
  ├─ preedit != "" → 候选栏显示 "ni" + 候选
  └─ 两者皆空      → 英文直通（ascii_mode 或引擎未就绪时）
```

- 数字键在组合态下语义是「选第 N 个候选」，与符号页冲突 → 中文模式且 `hasComposition` 时数字键走 `selectCandidate`。
- 退格：组合态 `BackSpace` 键码喂引擎；无组合态才删字符。
- 空格：组合态 = 选首个候选；无组合态 = 上屏空格。
- 回车/发送：先 `RimeGetCommit` 兜底，再执行 IME action。

### 5.3 生命周期与线程

| 时机 | 动作 |
| --- | --- |
| `Service.onCreate` | 起 `HandlerThread("rime")`；若首次运行则解压 assets，再 `init` + `deploy`（1–3 s，期间键盘英文直通） |
| `onStartInput` | `setOption("ascii_mode", !chineseMode)`，`selectSchema(prefs.schemaId)` |
| `onFinishInputView` | `clearComposition`，候选栏清空 |
| `Service.onDestroy` | `destroy()`，回收线程 |
| 切 schema | 主线程只发命令，`selectSchema` 在 rime 线程执行后回调刷新候选栏 |

librime 不是线程安全的：所有 native 调用必须串行在同一线程。

### 5.4 性能与体积

| 指标 | 目标 | 备注 |
| --- | --- | --- |
| `processKey` 单次 | < 5 ms | 主线程可接受；超 8 ms 再考虑异步预取 |
| 首次 deploy | < 3 s | 后台线程 + 键盘顶部「词库准备中」 |
| 常驻内存 | +15–25 MB | 词库 mmap，低端机注意 |
| 包体 | arm64 +8–10 MB（so 6 MB + 词库） | 词库可首启下载，节省安装体积 |

## 6. 分阶段实施

| 阶段 | 内容 | 验收 |
| --- | --- | --- |
| P0（1–2 天） | 预编译 so 入库 + JNI 薄壳 + `init/deploy` 打通 | logcat 打印 `Rime schema: luna_pinyin`，`RimeProcessKey` 返回 true |
| P1（2–3 天） | 全拼组合输入 + 候选栏 + 上屏/退格/空格/数字选词 | 输入 `nihao` → 「你好」上屏，候选可翻页 |
| P2（1–2 天） | 双拼 6 方案 + 五笔 schema 接入 + 设置页切换 | 小鹤 `nihk` / 微软 `nihk` / 自然码 `nihz` 均出「你好」；五笔 `wqvb` → 你好 |
| P3（1–2 天） | 简繁/中英切换、userdb 落盘、升级覆盖策略 | 重启后词频保留；assets 升级不丢用户词 |
| P4（1 天） | 体积优化（ABI split / 词库裁剪）、GPL 与词库许可审查 | release 包 < 15 MB，LICENSE 清单齐备 |

## 7. 风险

| 风险 | 影响 | 应对 |
| --- | --- | --- |
| librime 预编译版本与 NDK/STL 不匹配 | 运行期 `UnsatisfiedLinkError` | 固定 NDK + `c++_shared`，CI 缓存产物；先单 ABI PoC |
| Trime JNI 是 GPL-3.0 | 闭源分发违规 | 走自建薄壳（本方案默认） |
| 词库许可混杂 | 上架被拒/下架 | 只用 Apache-2.0/MIT 词库，保留 LICENSE 与来源说明 |
| 首启 deploy 卡顿或失败 | 中文不可用 | 失败降级英文直通 + 设置页「重建词库」 |
| 部分 ROM 杀进程导致引擎重载 | 首次按键延迟 | `init` 幂等 + 懒加载 |

## 8. 先做哪一步

先跑 P0：把 `librime.so`（arm64）+ 一个 `luna_pinyin` 词库塞进 `assets`，JNI 只实现 `init/processKey/getCommit` 三个方法，用 `adb logcat` 验证「能不能出字」。这一步通过后，UI 与 schema 都是增量工作。
