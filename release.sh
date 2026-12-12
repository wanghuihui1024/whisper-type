#!/usr/bin/env bash
# 发版：编译 release 包 -> 算 sha256 -> 生成发行版说明 -> （可选）自动发布到 Gitee
#
# 用法（项目根目录）：
#   bash release.sh -m "修复状态栏间距"          # 只产出 apk + 说明，手动上传
#   bash release.sh -m "..." --publish           # 自动建 Release 并上传附件（需 GITEE_TOKEN）
#
# 更新说明规范（弹窗里一个功能点一行、带数字序号）：
#   -m 条目用「；」分隔，如：-m "新增xx；修复yy；优化zz"
#   脚本会按条目生成 "1. 新增xx\n2. 修复yy\n3. 优化zz"，已有序号/纯换行写法也能自动整理。
#   就一句话时不加序号；分号后直接写下一条，不要把几个功能点写在同一条里。
#
# 发版前必须做的两件事：
#   1. 改 app/build.gradle.kts 里的 versionCode（+1）和 versionName
#      versionCode 不递增，老版本就收不到更新提示
#   2. 首次发版前确认空壳仓库已建好（只放 README，不放源码）
#
# 产物命名：build/qingyu_type_v<versionName>.apk（附件统一用这个名字）
# 分支约定：先开 release/v<versionName>，改版本号 -> 发版 -> 快进合入 master -> 在 master 上打 tag
#
# 环境变量：
#   GITEE_TOKEN  发布用令牌（只勾 projects 权限即可，别用账号密码）
#   GITEE_REPO   默认 junjie2048/aiime

set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

REPO="${GITEE_REPO:-junjie2048/whisper-type}"
APK=app/build/outputs/apk/release/app-release.apk
GRADLE=app/build.gradle.kts

NOTE=""
PUBLISH=0
for ((i = 1; i <= $#; i++)); do
  case "${!i}" in
    -m | --message)
      i=$((i + 1)); NOTE="${!i}" ;;
    --publish) PUBLISH=1 ;;
    -h | --help)
      sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "未知参数: ${!i}"; exit 2 ;;
  esac
done

# ---------- 0. 版本号 ----------
CODE=$(grep -m1 'versionCode = ' "$GRADLE" | grep -oE '[0-9]+')
NAME=$(grep -m1 'versionName = ' "$GRADLE" | grep -oE '"[^"]+"' | tr -d '"')
[ -n "$CODE" ] && [ -n "$NAME" ] || { echo "✗ 读不到 versionCode/versionName"; exit 1; }
echo "→ 版本 $NAME ($CODE)  仓库 $REPO"

# 提醒：别用同一个 versionCode 发两次，否则老用户永远收不到更新
if [ -f ".debug/last_release_code" ]; then
  LAST=$(cat .debug/last_release_code)
  if [ "$LAST" = "$CODE" ]; then
    echo "! versionCode 还是 $CODE，与上次发版相同。确认要继续？（Ctrl-C 中断）"
    sleep 3
  fi
fi

# ---------- 1. 编译 ----------
echo "→ 编译 release…"
# Windows 下 gradlew 在 Git Bash 里会因为环境变量过大报 xargs: environment is too large
env -i \
  HOME="$HOME" \
  USERPROFILE="$USERPROFILE" \
  SYSTEMROOT="$SYSTEMROOT" \
  PATH="$PATH" \
  JAVA_HOME="${JAVA_HOME:-}" \
  ANDROID_HOME="${ANDROID_HOME:-}" \
  ./gradlew assembleRelease -q 2>&1 | grep -vE "^w:|warning:|^X$" || true
[ -f "$APK" ] || { echo "✗ 编译失败，没有产出 $APK"; exit 1; }

# ---------- 2. 校验签名 ----------
# 发版包的证书必须和 keystore/aiime-release.jks 一致。
# 换了电脑、忘了拷 keystore、或者退回了 debug 签名，都会在这里被拦住——
# 否则发出去的包老用户一律 INSTALL_FAILED_UPDATE_INCOMPATIBLE（Flyme 显示「安装包无效或不兼容」）。
echo "→ 校验签名…"
EXP_SHA="${EXPECTED_CERT_SHA256:-8d7abb84824723d74f7ef1901da647416fc6da7cad27f6d50e8933e5d03fa5e0}"
BT=$(ls -d "${ANDROID_HOME:-$HOME/AndroidSdk}"/build-tools/* 2>/dev/null | tail -1)
AS=""
[ -n "${BT:-}" ] && [ -f "$BT/apksigner.bat" ] && AS="$BT/apksigner.bat"
[ -z "$AS" ] && [ -n "${BT:-}" ] && [ -f "$BT/apksigner" ] && AS="$BT/apksigner"
[ -n "$AS" ] || { echo "✗ 找不到 apksigner（build-tools 目录：${BT:-未找到}）"; exit 1; }

CERTS=$("$AS" verify --print-certs "$APK" 2>&1 | tr -d '\r')
ACT_SHA=$(printf '%s\n' "$CERTS" | grep -m1 'SHA-256 digest' | grep -oE '[0-9a-f]{64}')
DN=$(printf '%s\n' "$CERTS" | grep -m1 'certificate DN' | sed 's/.*DN: //')
echo "  证书: ${DN:-未知}"
echo "  SHA-256: ${ACT_SHA:-未取到}"
if [ "$ACT_SHA" != "$EXP_SHA" ]; then
  cat <<EOF
✗ 签名证书不匹配，已中止发版。
  期望: $EXP_SHA
  实际: ${ACT_SHA:-未取到}
原因多半是：换电脑没拷 keystore/aiime-release.jks 与 local.properties 里的密码，
或者被人改成了 debug 签名。这样发出去老用户一定装不上。
EOF
  exit 1
fi
echo "  ✓ 与正式证书一致"

# ---------- 3. 重命名产物（附件统一叫 qingyu_type_v<版本>.apk） ----------
# 客户端 Updater 只按 assets 里第一个 .apk 取 browser_download_url，文件名随意；
# 统一命名只为便于用户手动下载时分辨版本。
DIST="build/qingyu_type_v$NAME.apk"
mkdir -p build
cp -f "$APK" "$DIST"
echo "→ 产物：$DIST"

# ---------- 3.1 说明（不放 versionCode/sha256，技术字段不进发行说明） ----------
# NOTE 里的换行、「；」都算一条功能点的分隔符，统一整理成「1. xx / 2. yy」一行一条，
# 已经带序号的去掉原序号再重排。客户端弹窗也会再整理一遍，双保险。
NOTES=$(RELEASE_NOTE="$NOTE" python -c 'import os,re
raw=os.environ.get("RELEASE_NOTE","")
items=[]
for part in re.split(r"[；;]+ *|\n+", raw):
    p=re.sub(r"[ \t\u3000]+"," ",part).strip()
    p=re.sub(r"^\s*(?:[（(]?\d{1,2}[)）.、:：]|[-*+·•])\s*","",p).strip()
    p=p.rstrip("。；;，, ").strip()
    if p: items.append(p)
if len(items)==1: print(items[0])
elif items: print("\n".join(f"{i+1}. {s}" for i,s in enumerate(items)))
else: print("常规更新。")')
[ -n "${NOTES:-}" ] || NOTES="${NOTE:-常规更新。}"
SIZE=$(stat -c %s "$DIST" 2>/dev/null || echo 0)
HASH=$(sha256sum "$DIST" | cut -d' ' -f1)
OUT="build/release-notes-v$NAME.md"
mkdir -p build
cat >"$OUT" <<EOF
## 轻语输入法 v$NAME

${NOTES}

安装包大小：$(awk -v s="$SIZE" 'BEGIN{printf "%.1f MB", s/1048576}')
EOF
echo "→ 说明文件：$OUT"
echo "  sha256 $HASH"
mkdir -p .debug && echo "$CODE" >.debug/last_release_code

# ---------- 3.2 更新清单 update.json ----------
# 客户端第一版本源读 GitHub/Gitee 的 raw 静态 JSON，不占 API 配额：
#   https://gitee.com/<repo>/raw/master/update.json
# 只在「发行版附件上传完之后」提交它，否则客户端会拿到新版号但下载 404。
python - "$CODE" "$NAME" "$REPO" "$OUT" "$SIZE" "$HASH" <<'PY'
import json, os, sys
code, name, repo, notes, size, sha = sys.argv[1:7]
data = {
    "versionCode": int(code),
    "versionName": name,
    "apkUrl": f"https://gitee.com/{repo}/releases/download/v{name}/qingyu_type_v{name}.apk",
    "changelog": open(notes, encoding="utf-8").read().split("\n", 2)[2].rsplit("安装包大小", 1)[0].strip(),
    "sha256": sha,
    "size": int(size),
}
os.makedirs("build", exist_ok=True)
with open("build/update.json", "w", encoding="utf-8", newline="\n") as f:
    json.dump(data, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY
echo "→ 版本清单草案：build/update.json（发布完附件后再提交到 master）"

# ---------- 4. 发布 ----------
if [ "$PUBLISH" -eq 0 ]; then
  cat <<EOF

手动发布步骤（约 1 分钟）：
  1. 打开 https://gitee.com/$REPO/releases/new
  2. 标签填 v$NAME，标题填 v$NAME，说明粘贴 $OUT 的内容
  3. 附件上传 $DIST
  4. 发布
  5. 附件确认可下载后，把清单提交进 master：
       cp build/update.json update.json
       git commit -am "chore(release): update.json 指向 v$NAME" && git push origin master
     （顺序不能反——客户端第一源就是 raw 的 update.json，附件没传完会下载 404）

注意：仓库同时存放源码和发行版，tag 打在 master 上。
EOF
  exit 0
fi

[ -n "${GITEE_TOKEN:-}" ] || { echo "✗ 没有 GITEE_TOKEN，无法自动发布"; exit 1; }
echo "→ 创建发行版…"
RESP=$(curl -sS -X POST "https://gitee.com/api/v5/repos/$REPO/releases" \
  -H "Content-Type: application/json;charset=UTF-8" \
  -d "$(python - "$GITEE_TOKEN" "v$NAME" "$OUT" <<'PY'
import json, sys
token, tag, notes = sys.argv[1], sys.argv[2], sys.argv[3]
print(json.dumps({
    "access_token": token,
    "tag_name": tag,
    "name": tag,
    "body": open(notes, encoding="utf-8").read(),
    "target_commitish": "master",
    "prerelease": False,
}, ensure_ascii=False))
PY
)")
ID=$(printf '%s' "$RESP" | python -c 'import json,sys; print(json.load(sys.stdin).get("id",""))' 2>/dev/null || true)
[ -n "$ID" ] || { echo "✗ 建发行版失败：$RESP"; exit 1; }

echo "→ 上传附件 $DIST（约 $(awk -v s="$SIZE" 'BEGIN{printf "%.0f", s/1048576}') MB）…"
curl -sS -X POST "https://gitee.com/api/v5/repos/$REPO/releases/$ID/attach_files" \
  -F "access_token=$GITEE_TOKEN" \
  -F "file=@$DIST" | head -c 300
echo
echo "✓ 已发布 https://gitee.com/$REPO/releases/tag/v$NAME"
echo "  客户端下次打开键盘/主界面即会实时检查更新"
echo
echo "最后一步（必做，否则客户端更新源仍是旧版本号）："
echo "  cp build/update.json update.json"
echo "  git add update.json && git commit -m \"chore(release): update.json 指向 v$NAME\" && git push origin master"
