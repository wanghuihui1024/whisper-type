# -*- coding: utf-8 -*-
"""给 tools/industry_words.txt 回填拼音与权重。

拼音取法（按可靠性排序）：
1. tools/pinyin_overrides.txt 里的手工指定；
2. 用词库做一次「最长匹配 + 词频打分」的切分，取切出来各段的词典拼音
   （这样「并购重组」会切到「重组 chong zu」，不会按单字读成 zhong）；
3. 词库切不出来时退回单字读音（char_pinyin.txt + 单字词频选常用音）。

用法：python tools/fill_pinyin.py [--dry-run]
"""
import math
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORDS = os.path.join(ROOT, "tools", "industry_words.txt")
OVERRIDES = os.path.join(ROOT, "tools", "pinyin_overrides.txt")
CHAR_PINYIN = os.path.join(ROOT, "app", "src", "main", "assets", "rime", "char_pinyin.txt")
DICT = os.path.join(ROOT, "app", "src", "main", "assets", "rime", "luna_pinyin.dict.yaml")

PENALTY = 13.82  # librime: Σln(词权重) − 13.82×词数


def load_char_readings():
    readings = {}
    with open(CHAR_PINYIN, "r", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) == 2 and len(parts[0]) == 1:
                vals = [p.strip() for p in parts[1].split(",") if p.strip()]
                readings[parts[0]] = list(dict.fromkeys(vals))
    return readings


def load_dict():
    """text -> (pinyin, weight)，同一词取最高权重。"""
    entries = {}
    syllables = set()
    with open(DICT, "r", encoding="utf-8") as f:
        for line in f:
            if line.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3 or not parts[-1].isdigit():
                continue
            word, pinyin, weight = parts[0], parts[1], int(parts[-1])
            if not pinyin or " " in word:
                continue
            if len(word) == 1 and " " not in pinyin:
                syllables.add(pinyin)
            old = entries.get(word)
            if old is None or weight > old[1]:
                entries[word] = (pinyin, weight)
    return entries, syllables


def load_overrides():
    table = {}
    if not os.path.exists(OVERRIDES):
        return table
    with open(OVERRIDES, "r", encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) == 2:
                table[parts[0].strip()] = parts[1].strip()
    return table


def segment(word, entries):
    """词库内最大概率切分，返回 (pinyin, segments) 或 None。"""
    n = len(word)
    best = [None] * (n + 1)
    best[0] = (0.0, [])
    for i in range(1, n + 1):
        for j in range(max(0, i - 8), i):
            if best[j] is None:
                continue
            seg = word[j:i]
            hit = entries.get(seg)
            if not hit:
                continue
            score = best[j][0] + math.log(hit[1]) - PENALTY
            if best[i] is None or score > best[i][0]:
                best[i] = (score, best[j][1] + [seg])
    return best[n] if best[n] else None


def main():
    dry = "--dry-run" in sys.argv
    readings = load_char_readings()
    entries, syllables = load_dict()
    overrides = load_overrides()

    lines = open(WORDS, "r", encoding="utf-8").read().split("\n")
    seen, out = set(), []
    unknown, invalid, changed, fallback = [], [], [], []
    n_words = 0

    for line in lines:
        if not line.strip() or line.lstrip().startswith("#"):
            out.append(line)
            continue
        parts = line.split("\t")
        word = parts[0].strip()
        if word in seen:
            continue
        seen.add(word)
        n_words += 1

        # 单字默认读音（兜底）
        char_py = []
        for ch in word:
            if ch not in readings:
                unknown.append((word, ch))
            hit = entries.get(ch)
            if hit:
                char_py.append(hit[0])
            elif ch in readings:
                char_py.append(readings[ch][0])
        char_guess = " ".join(char_py)

        pinyin, segs = char_guess, []
        if word in overrides:
            pinyin, segs = overrides[word], ["override"]
        else:
            res = segment(word, entries)
            if res and len(res[1]) > 0:
                py = []
                ok = True
                for seg in res[1]:
                    sp = entries[seg][0].split()
                    if len(sp) != len(seg):
                        ok = False
                        break
                    py.extend(sp)
                if ok and len(py) == len(word):
                    pinyin, segs = " ".join(py), res[1]
                else:
                    fallback.append(word)
            else:
                fallback.append(word)

        if pinyin != char_guess and word not in overrides:
            changed.append((word, char_guess, pinyin, " ".join(segs)))

        bad = [s for s in pinyin.split() if s not in syllables]
        if bad:
            invalid.append((word, pinyin, bad))

        weight = "50000" if len(word) == 2 else "1000000"
        out.append("%s\t%s\t%s" % (word, pinyin, weight))

    print("词条 %d，切分改音 %d，退回单字 %d，生僻字 %d，非法音节 %d"
          % (n_words, len(changed), len(fallback), len(unknown), len(invalid)))
    for w, ch in unknown[:20]:
        print("  生僻字 %s: %s" % (w, ch))
    for w, p, bad in invalid[:20]:
        print("  非法音节 %s %s -> %s" % (w, p, bad))
    print("\n--- 切分结果与单字读法不同的词 ---")
    for w, old, new, segs in changed:
        print("%s\t%s -> %s\t(%s)" % (w, old, new, segs))
    print("\n--- 词库切不出、退回单字读音的词 ---")
    print("、".join(fallback) if fallback else "(无)")

    if not dry:
        open(WORDS, "w", encoding="utf-8", newline="\n").write("\n".join(out))
        print("\n已回填", WORDS)
    return 0


if __name__ == "__main__":
    sys.exit(main())