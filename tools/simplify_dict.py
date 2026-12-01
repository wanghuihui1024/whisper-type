"""把 luna_pinyin 词库整体转成简体，供全拼/双拼共用。

背景：明月拼音词库以繁体为正体，运行时靠 OpenCC 的 simplifier 转简体；
但 librime 链接的 OpenCC 版本与能拿到的 ocd2 数据格式不匹配，加载失败。
改成打包阶段一次性转换，运行时零依赖。
"""
import os
import sys
import opencc

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'app/src/main/assets/rime/luna_pinyin.dict.yaml')
DST = SRC

conv = opencc.OpenCC('t2s')

out = []
seen = {}
changed = 0
removed = 0

for raw in open(SRC, encoding='utf-8', newline=''):
    line = raw.rstrip('\n')
    if not line or line.startswith('#') or '\t' not in line:
        out.append(line)
        continue

    parts = line.split('\t')
    word = parts[0]
    simp = conv.convert(word) if word else word
    if simp != word:
        changed += 1
    parts[0] = simp

    key = (simp, parts[1] if len(parts) > 1 else '')
    weight = 0.0
    if len(parts) > 2:
        try:
            weight = float(parts[2])
        except ValueError:
            weight = 0.0

    if key in seen:
        idx = seen[key]
        prev = out[idx]
        prev_parts = prev.split('\t')
        prev_weight = 0.0
        if len(prev_parts) > 2:
            try:
                prev_weight = float(prev_parts[2])
            except ValueError:
                prev_weight = 0.0
        if weight > prev_weight:
            out[idx] = '\t'.join(parts)
        removed += 1
        continue

    seen[key] = len(out)
    out.append('\t'.join(parts))

open(DST, 'w', encoding='utf-8', newline='\n').write('\n'.join(out) + '\n')
print('转换字数', changed, '合并重复', removed, '输出行数', len(out))
