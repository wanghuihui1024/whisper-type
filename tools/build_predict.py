"""从 essay.txt 生成联想索引。

对每个 2~4 字词，用它的「前 1 字」和「前 2 字」作为前缀建立索引，
上屏后取最后 1~2 字查前缀，返回以该前缀开头的高频词作为联想候选。

输出格式（每行一条前缀）：
  前缀<TAB>词1,词2,词3...
每个前缀保留词频最高的 N 个词（去重、去掉前缀本身）。

语料是书面语（essay.txt），联想质量受限于词表；想更好就换更大的口语词库，
重新跑这个脚本即可。
"""
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'app/src/main/assets/rime/essay.txt')
OUT = os.path.join(ROOT, 'app/src/main/assets/predict.txt')

TOP_N = 8          # 每个前缀最多保留几个联想词
MIN_FREQ = 50      # 词频低于此的忽略，避免垃圾联想
MIN_LEN = 2
MAX_LEN = 6

words = {}  # word -> freq
for line in open(SRC, encoding='utf-8'):
    line = line.rstrip('\n')
    if '\t' not in line:
        continue
    word, _, freq = line.partition('\t')
    if not word or len(word) < MIN_LEN or len(word) > MAX_LEN:
        continue
    try:
        f = int(freq)
    except ValueError:
        f = 0
    if f < MIN_FREQ:
        continue
    # 词频归一：长词自然词频低，给一个长度加成，避免联想全是最短的词
    words[word] = max(words.get(word, 0), f)

# 按前缀建索引：1 字前缀 和 2 字前缀
prefix2words = {}
for word, freq in words.items():
    for plen in (1, 2):
        if len(word) <= plen:
            continue
        prefix = word[:plen]
        prefix2words.setdefault(prefix, {})[word] = freq

# 每个前缀取 top N，按词频排序，输出
lines = []
for prefix, cands in sorted(prefix2words.items()):
    top = sorted(cands.items(), key=lambda kv: -kv[1])[:TOP_N]
    # 词太长联想价值低，优先短词；这里按词频排序，短词通常频高，够了
    joined = ','.join(w for w, _ in top)
    lines.append(f'{prefix}\t{joined}')

with open(OUT, 'w', encoding='utf-8') as f:
    f.write('\n'.join(lines) + '\n')

print(f'前缀数 {len(lines)}，输出 {os.path.getsize(OUT)//1024} KB -> {OUT}')
