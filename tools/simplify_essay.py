"""把 essay.txt 词频语料转成简体。

词库已转简体，但语料仍是繁体，导致「天氣」「不錯」这类词组匹配不上，
整句只能按单字拼，出现「今天天起步撒」这种怪候选。
重复项合并时取较大权重，避免虚高。
"""
import os
import opencc

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'app/src/main/assets/rime/essay.txt')

conv = opencc.OpenCC('t2s')
out = []
index = {}
changed = 0
merged = 0

for raw in open(SRC, encoding='utf-8', newline=''):
    line = raw.rstrip('\n')
    if not line or '\t' not in line:
        out.append(line)
        continue

    word, _, weight_text = line.partition('\t')
    simp = conv.convert(word)
    if simp != word:
        changed += 1

    try:
        weight = float(weight_text)
    except ValueError:
        weight = 0.0

    if simp in index:
        i = index[simp]
        prev_w = float(out[i].split('\t')[1])
        if weight > prev_w:
            out[i] = f'{simp}\t{int(weight)}'
        merged += 1
        continue

    index[simp] = len(out)
    out.append(f'{simp}\t{int(weight)}')

open(SRC, 'w', encoding='utf-8', newline='\n').write('\n'.join(out) + '\n')
print('转换', changed, '合并', merged, '输出行数', len(out))
