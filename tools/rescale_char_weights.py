#!/usr/bin/env python3
"""一次性把 luna_pinyin.dict.yaml 的单音节（单字）权重整体除以 SCALE。

背景（2026-12-12）：合并字库后单字用的是原始字频（如 一=35278860、个=14789414），
多字词还是原明月的相对量级（你好=332885）。librime 组句时按 log(weight) 累加，
5 个高词频单字的和会吃掉 1e7 权重的长词，整句退化成「最近长了一首个」这种单字拼凑。
按 rime 官方 py 词库惯例缩小单字量级后，组句才会回到「词优先」。

只动单音节条目（拼音列无空格），字间相对顺序不变，只改「字 vs 词」的配平；
多音节词一律不动。用法：python3 rescale_char_weights.py <dict.yaml> [scale]
"""
import sys

SCALE = 1_000_000


def main() -> int:
    path = sys.argv[1]
    scale = float(sys.argv[2]) if len(sys.argv) > 2 else SCALE
    if scale <= 0:
        print("scale 必须为正数")
        return 2

    out = []
    scaled = 0
    with open(path, encoding="utf-8") as f:
        for line in f:
            stripped = line.rstrip("\n")
            if not stripped or stripped.startswith("#") or stripped.startswith("...") \
                    or ":" in stripped.split("\t")[0] or stripped.count("\t") != 2:
                out.append(line)
                continue
            text, pinyin, weight = stripped.split("\t")
            if " " not in pinyin.strip():
                new = int(round(float(weight) / scale))
                out.append(f"{text}\t{pinyin}\t{new}\n")
                scaled += 1
            else:
                out.append(line)

    with open(path, "w", encoding="utf-8", newline="") as f:
        f.writelines(out)
    print(f"scaled {scaled} single-syllable entries by 1/{scale:g}")
    return 0


if __name__ == "__main__":
    sys.exit(main())