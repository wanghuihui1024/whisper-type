#!/usr/bin/env python3
"""给全部拼音方案追加八股文语言模型补丁（__patch 列表写法）。

用法：python3 add_grammar_patch.py
- luna_pinyin：并入已有 __patch 列表（保留 luna_pinyin.custom）
- 8 个 double_pinyin_*.schema.yaml + t9_pinyin.schema.yaml：文件末尾追加
  顶层 __patch 列表。幂等：已含 grammar:/hans 的文件跳过。
"""
import io
import os

R = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "rime")
R = os.path.normpath(R)

COMMENT = "# 语言模型（八股文）：整句组句按语言模型打分，用官方 bgw 整句模型\n"
BLOCK = COMMENT + "__patch:\n- grammar:/hans\n"

targets = [
    "double_pinyin.schema.yaml",
    "double_pinyin_abc.schema.yaml",
    "double_pinyin_flypy.schema.yaml",
    "double_pinyin_mspy.schema.yaml",
    "double_pinyin_pyjj.schema.yaml",
    "double_pinyin_sogou.schema.yaml",
    "double_pinyin_st.schema.yaml",
    "double_pinyin_ziguang.schema.yaml",
    "t9_pinyin.schema.yaml",
]

for name in targets:
    path = os.path.join(R, name)
    with io.open(path, encoding="utf-8") as f:
        s = f.read()
    if "grammar:/hans" in s:
        print("skip (already):", name)
        continue
    if not s.endswith("\n"):
        s += "\n"
    # 去掉尾部孤零零的注释行，避免注释悬在补丁块前面变成两份
    s = s.rstrip("\n")
    if s.endswith(COMMENT.rstrip("\n")):
        s = s[: -len(COMMENT.rstrip("\n"))].rstrip("\n")
    s += "\n\n" + BLOCK
    with io.open(path, "w", encoding="utf-8", newline="") as f:
        f.write(s)
    print("patched:", name)

# luna：并入已有列表
p = os.path.join(R, "luna_pinyin.schema.yaml")
with io.open(p, encoding="utf-8") as f:
    s = f.read()
if "grammar:/hans" not in s:
    old = "__patch:\n- luna_pinyin.custom:/patch?"
    new = "__patch:\n- grammar:/hans\n- luna_pinyin.custom:/patch?"
    if old in s:
        s = s.replace(old, new)
        with io.open(p, "w", encoding="utf-8", newline="") as f:
            f.write(s)
        print("patched: luna_pinyin.schema.yaml")
    else:
        print("!! luna_pinyin.schema.yaml 未找到预期 __patch 结构，请手工检查")
else:
    print("skip (already): luna_pinyin.schema.yaml")