# 第三方组件与许可证

本项目的中文输入能力基于 Rime 生态，**不是全部 MIT/Apache**，分发前请确认下列条款。

## 二进制

| 文件 | 来源 | 许可证 |
| --- | --- | --- |
| `app/src/main/jniLibs/*/liblibrime_jni.so` | [in-put/trime-prebuilt](https://github.com/in-put/trime-prebuilt) 的 `prebuilt.zip`（librime + JNI 绑定） | **GPL-3.0-or-later**（Trime JNI 层） |
| 其中静态链接的 librime | [rime/librime](https://github.com/rime/librime) | BSD-3-Clause |
| 其中静态链接的 OpenCC / yaml-cpp / leveldb / marisa-trie / snappy / glog | 各自上游 | Apache-2.0 / MIT / BSD |

> `liblibrime_jni.so` 由 Trime 构建，含 GPL-3.0 代码。**闭源分发整个 APK 会违反 GPL**。
> 若需闭源，须改为自行编译的薄 JNI（只依赖 BSD 的 librime C API），见 `docs/RIME-INTEGRATION.md` 第 1 节。

## 词库与方案（`app/src/main/assets/rime/`）

| 文件 | 来源仓库 | 许可证 |
| --- | --- | --- |
| `luna_pinyin.schema.yaml`、`luna_pinyin.dict.yaml` | [rime/rime-luna-pinyin](https://github.com/rime/rime-luna-pinyin) | GPL-3.0-or-later（词表另含 CC-CEDICT 等来源声明） |
| `pinyin.yaml` | 同上 | 同上 |
| `double_pinyin*.schema.yaml`（7 个，含 `double_pinyin_ziguang`） | 前 6 个来自 [rime/rime-double-pinyin](https://github.com/rime/rime-double-pinyin)；紫光来自 [waveform/ziguang_shuangpin](https://github.com/waveform/ziguang_shuangpin) | 前者 GPL-3.0-or-later；**后者仓库未附 LICENSE 文件**，见下方提示 |
| `wubi86.schema.yaml`、`wubi86.dict.yaml`、`wubi_pinyin.schema.yaml` | [rime/rime-wubi](https://github.com/rime/rime-wubi) | GPL-3.0-or-later（码表源自 ibus-table） |
| `wubi98.schema.yaml`、`wubi98.dict.yaml` | [lotem/rime-wubi98](https://github.com/lotem/rime-wubi98) | GPL-3.0（码表源自 ibus-table） |
| `pinyin_simp.schema.yaml`、`pinyin_simp.dict.yaml` | [rime/rime-pinyin-simp](https://github.com/rime/rime-pinyin-simp) | LGPL-3.0-or-later（供五笔拼音反查使用） |
| `essay.txt` | [rime/rime-essay](https://github.com/rime/rime-essay) | LGPL-3.0-or-later |
| `default.yaml`、`key_bindings.yaml`、`punctuation.yaml`、`symbols.yaml` | [rime/rime-prelude](https://github.com/rime/rime-prelude) | Apache-2.0 |
| `predict.txt`（上屏联想索引） | 由 `tools/build_predict.py` 从 [rime-ice](https://github.com/iDvel/rime-ice) 的 `base.dict.yaml` + `ext.dict.yaml` 生成（**未打包原词库，只打包衍生索引**） | rime-ice 为 GPL-3.0；索引是衍生数据，按 GPL-3.0 分发 |

> **联想索引数据源说明**：`predict.txt` 是「前 2 字 → 剩余部分」的联想索引，由 rime-ice 的 base（真实词频）+ ext（口语搭配）两个词库生成。腾讯词向量词库（tencent）是语义共现词、非前后继关系，会污染联想，已弃用。

已做的裁剪（见 `docs/RIME-INTEGRATION.md`）：

- 移除 `dependencies: stroke`、`reverse_lookup_translator`、`reverse_lookup` 配置（未打包笔画反查库与仓颉词库）
- 移除 `simplifier` / `zh_hans` / `zh_hant_*`（未打包 OpenCC 词典，简繁转换关闭）

> **词库已改为简体版**：`luna_pinyin.dict.yaml` 原为正体（繁体）优先，直接使用会打出「氣」「錯」这类字。
> 运行时靠 OpenCC 的 `simplifier` 转换走不通 —— librime 链接的 OpenCC 与可获取的 `*.ocd2` 数据格式不匹配，日志报 `opencc config not found`。
> 因此改为**打包前一次性转换**：`tools/simplify_dict.py` 用 OpenCC 把词库逐条转成简体并合并重复项（改了 18837 条、合并 3243 条）。
> 该文件因此是 rime-luna-pinyin 词库的衍生作品，仍按 GPL-3.0-or-later 分发。副作用：不支持繁体输出。

> **语料 `essay.txt` 同样需要转简体**（`tools/simplify_essay.py`）。词库转简体后语料仍是繁体，「天氣」「不錯」这类词组匹配不上，整句只能按单字拼，会出现「今天天起步撒」这种怪候选。

> **紫光双拼的许可证风险**：`waveform/ziguang_shuangpin` 仓库只有 4 个文件，**没有 LICENSE**。没有许可证等于默认保留所有权利，严格来说不能随 APK 分发。
> 自用/内测没问题；要公开上架前，二选一：联系作者取得授权，或去掉这个方案（其余 6 个双拼都来自 GPL 仓库，无此问题）。

## 结论

当前仓库整体应按 **GPL-3.0** 对待：自己用、内部测试没问题；公开分发（含上架应用商店）必须同时提供对应源码，或替换掉 GPL 组件。
