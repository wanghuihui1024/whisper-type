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
| `double_pinyin*.schema.yaml`（6 个） | [rime/rime-double-pinyin](https://github.com/rime/rime-double-pinyin) | GPL-3.0-or-later |
| `wubi86.schema.yaml`、`wubi86.dict.yaml` | [rime/rime-wubi](https://github.com/rime/rime-wubi) | GPL-3.0-or-later（码表源自 ibus-table） |
| `essay.txt` | [rime/rime-essay](https://github.com/rime/rime-essay) | LGPL-3.0-or-later |
| `default.yaml`、`key_bindings.yaml`、`punctuation.yaml`、`symbols.yaml` | [rime/rime-prelude](https://github.com/rime/rime-prelude) | Apache-2.0 |

已做的裁剪（见 `docs/RIME-INTEGRATION.md`）：

- 移除 `dependencies: stroke`、`reverse_lookup_translator`、`reverse_lookup` 配置（未打包笔画反查库）
- 移除 `simplifier` / `zh_hans` / `zh_hant_*`（未打包 OpenCC 词典，简繁转换关闭）

## 结论

当前仓库整体应按 **GPL-3.0** 对待：自己用、内部测试没问题；公开分发（含上架应用商店）必须同时提供对应源码，或替换掉 GPL 组件。
