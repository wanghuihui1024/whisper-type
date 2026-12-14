# 发布 Gitee 发行版（release.sh 的 PowerShell 版，Windows 上没有 bash 时用）
#
# 前提：已按约定完成 release/v<版本> 分支、改版本号、合入 master、打 tag。
#       本脚本只做「建 Release -> 传 APK -> 提交 update.json」这三步。
#
# 用法（项目根目录）：
#   pwsh -NoProfile -File tools\publish-release.ps1 -Token <新的 GITEE_TOKEN>
#
# 也可以用环境变量：$env:GITEE_TOKEN = "..." 后再跑，脚本会自己取用。
# 令牌在 https://gitee.com/profile/personal_access_tokens 生成，勾 projects 权限即可。

param(
  [string]$Token = $env:GITEE_TOKEN,
  [string]$Repo = "junjie2048/whisper-type",
  [switch]$SkipCommit
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $Token) { throw "没有令牌：-Token 或 `$env:GITEE_TOKEN 都要给一个" }

$gradle = "app/build.gradle.kts"
$code = (Select-String -Path $gradle -Pattern 'versionCode = (\d+)').Matches[0].Groups[1].Value
$name = (Select-String -Path $gradle -Pattern 'versionName = "([^"]+)"').Matches[0].Groups[1].Value
Write-Output "→ 版本 $name ($code)  仓库 $Repo"

$apk = "build/qingyu_type_v$name.apk"
$notes = "build/release-notes-v$name.md"
if (-not (Test-Path $apk)) { throw "缺少产物 $apk（先跑 gradlew assembleRelease 并复制命名）" }
if (-not (Test-Path $notes)) { throw "缺少说明 $notes" }

$tag = "v$name"
$utf8 = New-Object System.Text.UTF8Encoding($false)

# ---------- 1. 建 Release（已存在就复用） ----------
$list = curl.exe -sS "https://gitee.com/api/v5/repos/$Repo/releases/tags/$tag`?access_token=$Token" | ConvertFrom-Json
$id = $list.id
if ($id) {
  Write-Output "→ 该 tag 已有发行版（id=$id），复用"
} else {
  $body = [ordered]@{
    access_token = $Token
    tag_name     = $tag
    name         = $tag
    body         = Get-Content $notes -Raw
    target_commitish = "master"
    prerelease   = $false
  } | ConvertTo-Json -Depth 4
  [IO.File]::WriteAllText("$root\.debug\release_body.json", $body, $utf8)
  $resp = curl.exe -sS -X POST "https://gitee.com/api/v5/repos/$Repo/releases" `
    -H "Content-Type: application/json;charset=UTF-8" --data-binary "@.debug/release_body.json" | ConvertFrom-Json
  $id = $resp.id
  if (-not $id) { throw "建发行版失败：$($resp | ConvertTo-Json -Depth 3)" }
  Write-Output "→ 已建发行版 id=$id"
}

# ---------- 2. 上传附件 ----------
$sizeMb = [Math]::Round((Get-Item $apk).Length / 1MB, 0)
Write-Output "→ 上传 $apk（$sizeMb MB）…"
$up = curl.exe -sS -X POST "https://gitee.com/api/v5/repos/$Repo/releases/$id/attach_files" `
  -F "access_token=$Token" -F "file=@$apk" | ConvertFrom-Json
Write-Output "  附件：$($up.name) $($up.browser_download_url)"

# ---------- 3. 附件确认可下载后再提交 update.json ----------
$url = "https://gitee.com/$Repo/releases/download/$tag/qingyu_type_v$name.apk"
$head = curl.exe -sSI -L $url | Select-String "HTTP/"
Write-Output "  下载地址 $url -> $($head -join ' ')"
if (-not ($head -join ' ' -match "200")) { throw "附件地址还没准备好（可能是 Gitee 在后台打包），稍后再跑一次本脚本" }

if (-not $SkipCommit) {
  Copy-Item "build/update.json" "update.json" -Force
  git add update.json
  git commit -q -m "chore(release): update.json 指向 v$name"
  git push origin master
  New-Item -ItemType Directory -Force .debug | Out-Null
  Set-Content .debug/last_release_code $code
  Write-Output "→ update.json 已提交并推送"
}

Write-Output "✓ 发布完成 https://gitee.com/$Repo/releases/tag/$tag"
