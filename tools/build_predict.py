"""从词库生成联想索引（predict.txt）。

用法：
  python tools/build_predict.py                     # 用 rime-ice base + ext 补充
  python tools/build_predict.py <词库文件>...        # 指定词库

联想策略（关键）：
  - 用「前 2 字」作为 key，「剩余 >=2 字」作为联想值。例：
    「今天天气不错」→ key「今天」，value「天气不错」→ 上屏「今天」联想「天气不错」
  - 词频：base 词库有真实词频；ext/tencent 的词频全是 100 占位值，
    直接合并会污染排序。所以补充词的词频用「剩余部分的 base 词频」推算，
    查不到就用一个中等默认值，保证口语词能进来但排在高频词之后。

输出每行：key<TAB>value1,value2,...
"""
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'app/src/main/assets/predict.txt')

BASE = os.path.join(ROOT, '.debug/rime_ice_base.yaml')
EXT = os.path.join(ROOT, '.debug/rime_ice_ext.yaml')
# TENCENT 是腾讯词向量（语义共现词），不是前后继关系，会污染联想，弃用

TOP_N = 15
MIN_FREQ = 30
DEFAULT_FREQ = 8000   # 补充词（ext）的固定词频：让「天气不错」这类口语评价词能排进 top15


def load_words(path):
    """返回 {word: freq}，跳过注释和格式不正确的行。"""
    words = {}
    for line in open(path, encoding='utf-8'):
        line = line.rstrip('\n')
        if not line or line.startswith('#') or '\t' not in line:
            continue
        parts = line.split('\t')
        word = parts[0].strip()
        if not word or any(ch.isspace() for ch in word):
            continue
        if not (2 <= len(word) <= 8):
            continue
        freq = 0
        for p in reversed(parts[1:]):
            p = p.strip()
            try:
                freq = int(p)
                break
            except ValueError:
                continue
        if freq < MIN_FREQ:
            continue
        words[word] = max(words.get(word, 0), freq)
    return words


def build():
    base = load_words(BASE)
    ext = load_words(EXT)

    # 合并：base 优先（真实词频），ext 补充口语搭配。
    # ext 词频全是 100 占位，统一给一个固定低词频，排在 base 高频词之后、
    # 但能进入 top15 尾部。不能用「剩余部分的 base 词频」推算——
    # 「今天学校」的剩余「学校」在 base 里是超高频词，直接赋值会严重污染排序。
    words = dict(base)
    for w in ext:
        if w in words:
            continue
        words[w] = DEFAULT_FREQ

    # 前 2 字 key -> 剩余 >=2 字 value
    pred = {}
    for word, freq in words.items():
        if len(word) < 4:
            continue
        key = word[:2]
        rest = word[2:]
        if len(rest) < 2:
            continue
        d = pred.setdefault(key, {})
        d[rest] = max(d.get(rest, 0), freq)

    lines = []
    for key in sorted(pred):
        top = sorted(pred[key].items(), key=lambda kv: -kv[1])[:TOP_N]
        lines.append(f'{key}\t' + ','.join(v for v, _ in top))

    with open(OUT, 'w', encoding='utf-8') as f:
        f.write('\n'.join(lines) + '\n')
    print(f'词条 {len(words)}，key {len(lines)}，输出 {os.path.getsize(OUT)//1024} KB -> {OUT}')


if __name__ == '__main__':
    build()
