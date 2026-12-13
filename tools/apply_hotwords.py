# -*- coding: utf-8 -*-
"""把 tools/ 下的词表合并进 assets/rime/luna_pinyin.dict.yaml。

做两件事：
1. 词库里没有的词 -> 追加到对应词表的块里；
2. 词库里已有但权重更低的词 -> 就地提权（保留原有拼音，只改权重）。

幂等：重复跑不会产生重复词条或重复块。

用法：python tools/apply_hotwords.py [--dry-run]
"""
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DICT = os.path.join(ROOT, "app", "src", "main", "assets", "rime", "luna_pinyin.dict.yaml")

TABLES = [
    {
        "file": "hotwords.txt",
        "start": "# ===== 常用 App / 品牌热词（tools/hotwords.txt 生成，勿手改本段）=====",
        "end": "# ===== 热词块结束 =====",
    },
    {
        "file": "industry_words.txt",
        "start": "# ===== 行业常用词（tools/industry_words.txt 生成，勿手改本段）=====",
        "end": "# ===== 行业常用词块结束 =====",
    },
]


def load_words(path):
    rows, problems = [], []
    with open(path, "r", encoding="utf-8") as f:
        for no, raw in enumerate(f, 1):
            line = raw.rstrip("\n").rstrip("\r")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) != 3:
                problems.append("%s:%d 应有 3 列（词/拼音/权重）: %r"
                                % (os.path.basename(path), no, line))
                continue
            word, pinyin, weight = (p.strip() for p in parts)
            if not weight.isdigit():
                problems.append("%s:%d 权重不是整数: %r" % (os.path.basename(path), no, weight))
                continue
            if any(not (s.isalpha() and s.isascii()) for s in pinyin.split()):
                problems.append("%s:%d 拼音只允许字母音节: %r" % (os.path.basename(path), no, pinyin))
                continue
            rows.append((word, pinyin, int(weight)))
    return rows, problems


def main():
    dry = "--dry-run" in sys.argv
    tables = []
    problems = []
    for t in TABLES:
        rows, p = load_words(os.path.join(ROOT, "tools", t["file"]))
        problems += p
        tables.append((t, rows))
    if problems:
        print("\n".join(problems))
        print("存在格式问题，已中止。")
        return 1

    # 先把已有的块整段摘掉，这样块里的词会被当成“待重排”，重复跑也能保持幂等
    # （否则块里的词被算作“已存在”，重跑会把块清空，词就从词库里消失了）。
    # 统一换行：仓库里的词库是 CRLF，不归一化会让权重尾巴带上 \r，isdigit() 失效
    text = open(DICT, "rb").read().decode("utf-8")
    lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    for t in TABLES:
        if t["start"] in lines:
            s = lines.index(t["start"])
            e = lines.index(t["end"], s) if t["end"] in lines[s:] else s
            del lines[s:e + 1]

    index = {}
    for i, line in enumerate(lines):
        tab = line.find("\t")
        if tab > 0:
            index.setdefault(line[:tab], []).append(i)
    present = set(index)

    blocks = []
    for t, rows in tables:
        added, raised = [], []
        for word, pinyin, weight in rows:
            if word not in present:
                added.append((word, pinyin, weight))
                present.add(word)
                continue
            for i in index.get(word, []):
                parts = lines[i].split("\t")
                if len(parts) < 3 or not parts[-1].isdigit():
                    continue
                old = int(parts[-1])
                if old < weight:
                    parts[-1] = str(weight)
                    lines[i] = "\t".join(parts)
                    raised.append((word, old, weight))

        blocks.append([t["start"]]
                      + ["%s\t%s\t%d" % (w, p, g) for w, p, g in added]
                      + [t["end"]])

        print("%s：%d 条，新增 %d，提权 %d，未变 %d"
              % (t["file"], len(rows), len(added), len(raised),
                 len(rows) - len(added) - len(raised)))
        for w, p, g in added[:8]:
            print("  + %s\t%s\t%d" % (w, p, g))
        if len(added) > 8:
            print("  ... 其余新增 %d 条" % (len(added) - 8))

    payload = []
    for block in blocks:
        payload += [""] + block
    try:
        hdr = lines.index("...")
    except ValueError:
        hdr = 0
    lines[hdr + 1:hdr + 1] = payload

    if not dry:
        tmp = DICT + ".tmp"
        with open(tmp, "wb") as f:
            f.write("\n".join(lines).encode("utf-8"))
        os.replace(tmp, DICT)
    print("已写入" if not dry else "dry-run，未写入", DICT)
    return 0


if __name__ == "__main__":
    sys.exit(main())