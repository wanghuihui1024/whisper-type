#requires -Version 7.0
<#
.SYNOPSIS
    安卓 APK 安装自动确认助手（通过 adb 模拟点击安装器按钮）

.DESCRIPTION
    后台轮询手机界面，自动点击 vivo / 安卓系统安装器上的
    “继续安装 / 仍要安装 / 确认安装 / 立即安装 / 安装 / 完成”等按钮。
    支持两种用法：
      1) 自动执行 adb install，并在手机端弹窗时自动点击确认；
      2) 仅监控模式：手机上手动触发安装（文件管理器/浏览器下载后点击），脚本负责自动点。

.EXAMPLE
    .\adb-auto-install.ps1 -Apk "D:\apk\iflytek.apk"
    自动 adb 安装并处理所有确认弹窗。

.EXAMPLE
    .\adb-auto-install.ps1 -Apk "D:\apk\iflytek.apk" -Package com.iflytek.inputmethod
    额外在检测到目标包已安装后结束。

.EXAMPLE
    .\adb-auto-install.ps1 -MonitorOnly
    不执行 adb install，只监控并自动点击手机上的安装确认界面。

.EXAMPLE
    .\adb-auto-install.ps1 -MonitorOnly -DryRun
    只识别和记录按钮，不真正点击（用于验证识别效果）。

.NOTES
    若日志出现 “模拟点击被系统拒绝”，请在手机开发者选项中开启：
      - USB 调试（安全设置）/ USB 模拟点击（vivo 可能要求登录账号、插 SIM 卡）
      - USB 安装（允许通过 USB 安装应用，部分机型可直接静默安装）
#>
param(
    [string]$Adb = "C:\Android\sdk\platform-tools\adb.exe",

    # 要安装的 APK 路径；留空且未指定 -MonitorOnly 时仅监控
    [string]$Apk = "",

    # 目标应用包名（可选），用于判断安装是否完成，例如 com.iflytek.inputmethod
    [string]$Package = "",

    # 轮询间隔（毫秒）
    [int]$IntervalMs = 1200,

    # 最长运行时间（分钟），0 表示一直运行直到 Ctrl+C
    [int]$MaxMinutes = 30,

    # 测试用：只运行指定秒数（覆盖 MaxMinutes）
    [int]$DurationSeconds = 0,

    # 只识别不点击
    [switch]$DryRun,

    # 只监控手机端手动触发的安装，不执行 adb install
    [switch]$MonitorOnly,

    [string]$LogDir = ""
)

$ErrorActionPreference = "Continue"
if (-not $LogDir) { $LogDir = Join-Path $PSScriptRoot "logs" }
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$stamp   = Get-Date -Format "yyyyMMdd_HHmmss"
$logFile = Join-Path $LogDir "auto-install_$stamp.log"

function Write-Log {
    param([string]$Msg, [string]$Level = "INFO")
    $line = "{0} [{1}] {2}" -f (Get-Date -Format "HH:mm:ss"), $Level, $Msg
    Write-Host $line
    Add-Content -LiteralPath $logFile -Value $line -Encoding utf8
}

function Invoke-AdbText {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$AdbArgs)
    try {
        $out = & $Adb @AdbArgs 2>&1 | Out-String
        return $out
    } catch {
        return ""
    }
}

function Get-FocusedPackage {
    $out = Invoke-AdbText shell dumpsys window
    if (-not $out) { return "" }
    $m = [regex]::Match($out, "mCurrentFocus=Window\{[^}]*?\s+([\w\.]+)/")
    if ($m.Success) { return $m.Groups[1].Value }
    $m2 = [regex]::Match($out, "mFocusedApp=ActivityRecord\{[^}]*?\s+([\w\.]+)/")
    if ($m2.Success) { return $m2.Groups[1].Value }
    return ""
}

function Get-UiNodes {
    $remote = "/sdcard/auto_install_ui.xml"
    $local  = Join-Path $env:TEMP "auto_install_ui_$PID.xml"

    $dump = Invoke-AdbText shell uiautomator dump $remote
    if ($dump -notmatch "dumped") { return $null }

    Invoke-AdbText pull $remote $local | Out-Null
    if (-not (Test-Path -LiteralPath $local)) { return $null }

    try {
        [xml]$xml = Get-Content -LiteralPath $local -Raw -Encoding utf8
    } catch {
        return $null
    } finally {
        Remove-Item -LiteralPath $local -Force -ErrorAction SilentlyContinue
    }

    $nodes = New-Object System.Collections.Generic.List[object]
    foreach ($n in $xml.SelectNodes("//node")) {
        $text = ($n.text + " " + $n.GetAttribute("content-desc")).Trim()
        if (-not $text) { continue }

        $b = $n.bounds
        $m = [regex]::Match($b, "\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
        if (-not $m.Success) { continue }

        $x1 = [int]$m.Groups[1].Value; $y1 = [int]$m.Groups[2].Value
        $x2 = [int]$m.Groups[3].Value; $y2 = [int]$m.Groups[4].Value

        $nodes.Add([pscustomobject]@{
            Text      = $text
            X         = [int](($x1 + $x2) / 2)
            Y         = [int](($y1 + $y2) / 2)
            Clickable = ($n.clickable -eq "true")
            Class     = [string]$n.class
            Pkg       = [string]$n.package
        }) | Out-Null
    }
    return $nodes
}

# 排除词：这些按钮绝不能点
$script:ExcludePattern = "取消|暂不|稍后|卸载|返回|详情|设置|了解|更多|关闭|拒绝|禁止|去授权|去开启|去登录|登录账号|切换账号|知道了|我知道了"

# 强特征：文本本身就明确是“继续安装”，任何前台包名下都可点
$script:StrongPattern = "继续安装|仍要安装|仍然安装|确认安装|立即安装|安装应用|安装此应用|继续安装应用|仍要继续"

# 弱特征：仅在系统安装器/应用商店等包名前台时才点，避免误触其他 App
$script:WeakExact = @("安装", "确定", "继续", "完成", "确认")
$script:InstallerPkgPattern = "packageinstaller|bbk\.appstore|vivo.*(security|install|account)|securitycenter|permissioncontroller|appstore|installer"

function Select-InstallButton {
    param($Nodes, [string]$FocusPkg)

    $isInstaller = $FocusPkg -match $script:InstallerPkgPattern
    $strong = New-Object System.Collections.Generic.List[object]
    $weak   = New-Object System.Collections.Generic.List[object]

    foreach ($n in $Nodes) {
        $t = $n.Text
        if ($t -match $script:ExcludePattern) { continue }

        $buttonLike = $n.Clickable -or ($n.Class -match "Button")

        if ($t -match $script:StrongPattern) {
            # 强特征也要求是按钮形态（可点击或 Button 类），防止点到说明文字
            if ($buttonLike -or $t.Length -le 8) {
                $strong.Add($n) | Out-Null
            }
        }
        elseif ($isInstaller -and $buttonLike -and ($script:WeakExact -contains $t)) {
            $weak.Add($n) | Out-Null
        }
    }

    $pool = if ($strong.Count -gt 0) { $strong } else { $weak }
    if ($pool.Count -eq 0) { return $null }

    # 多个候选时：优先可点击的，其次位置更靠下（安装器主按钮通常在底部）
    return ($pool |
        Sort-Object @{Expression = { [int]$_.Clickable }; Descending = $true },
                    @{Expression = { $_.Y }; Descending = $true } |
        Select-Object -First 1)
}

function Tap-At {
    param([int]$X, [int]$Y)
    $r = Invoke-AdbText shell input tap $X $Y
    if ($r -match "SecurityException|INJECT_EVENTS|permission denied|not allowed") {
        Write-Log "模拟点击被系统拒绝（$r）。请在开发者选项开启『USB调试（安全设置）/USB模拟点击』，vivo 可能需登录账号并插 SIM 卡。" "ERROR"
        return $false
    }
    return $true
}

function Save-Screenshot {
    param([string]$Tag)
    $png = Join-Path $LogDir ("shot_{0}_{1}.png" -f (Get-Date -Format "HHmmss"), $Tag)
    # 用 cmd 重定向保证二进制不被 PowerShell 编码破坏
    cmd /c "`"$Adb`" exec-out screencap -p > `"$png`"" 2>$null
    if (Test-Path -LiteralPath $png) {
        Write-Log "截图已保存: $png"
    }
}

function Test-PackageInstalled {
    param([string]$Pkg)
    if (-not $Pkg) { return $false }
    $out = Invoke-AdbText shell pm list packages $Pkg
    return ($out -match [regex]::Escape($Pkg))
}

function Get-PackageUpdateTime {
    param([string]$Pkg)
    if (-not $Pkg) { return $null }
    $out = Invoke-AdbText shell dumpsys package $Pkg
    $m = [regex]::Match($out, "lastUpdateTime=(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2})")
    if ($m.Success) {
        try { return [datetime]::ParseExact($m.Groups[1].Value, "yyyy-MM-dd HH:mm:ss", $null) }
        catch { return $null }
    }
    return $null
}

# ---------------- 主流程 ----------------

if (-not (Test-Path -LiteralPath $Adb)) {
    Write-Host "找不到 adb: $Adb" -ForegroundColor Red
    exit 1
}

Write-Log "=== 自动安装助手启动 ==="
Write-Log "adb: $Adb"
Write-Log "模式: $(if ($MonitorOnly) { '仅监控' } elseif ($Apk) { 'adb install + 自动确认' } else { '仅监控（未指定 APK）' })"
if ($Package) { Write-Log "目标包名: $Package" }
if ($DryRun)   { Write-Log "DryRun：只识别不点击" "WARN" }

# 等待设备
$deviceReady = $false
for ($i = 0; $i -lt 30; $i++) {
    $state = (Invoke-AdbText get-state).Trim()
    if ($state -eq "device") { $deviceReady = $true; break }
    Write-Log "等待手机连接... (state=$state)" "WARN"
    Start-Sleep -Seconds 2
}
if (-not $deviceReady) {
    Write-Log "未检测到已授权的手机，请检查 USB 连接与调试授权。" "ERROR"
    exit 2
}
Write-Log "手机已连接: $((Invoke-AdbText devices).Trim() -split "`n" | Select-Object -Skip 1 -First 1)"

# 记录安装前的更新时间，覆盖安装时旧包全程存在，需用更新时间变化判断是否真正完成
$baselineUpdate = Get-PackageUpdateTime $Package
if ($Package) {
    if ($baselineUpdate) {
        Write-Log "安装前 $Package 更新时间: $($baselineUpdate.ToString('yyyy-MM-dd HH:mm:ss'))"
    } else {
        Write-Log "安装前 $Package 尚未安装（全新安装）"
    }
}

# 可选：后台启动 adb install（该命令在手机端确认前会阻塞，正好由监控循环并行点击）
$installProc = $null
$installLog  = $null
if ($Apk -and -not $MonitorOnly) {
    if (-not (Test-Path -LiteralPath $Apk)) {
        Write-Log "APK 文件不存在: $Apk" "ERROR"
        exit 3
    }
    $installLog = Join-Path $LogDir "adb-install_$stamp.log"
    $argString  = "install -r -d -g `"$Apk`""
    $installProc = Start-Process -FilePath $Adb -ArgumentList $argString `
        -RedirectStandardOutput $installLog -RedirectStandardError "$installLog.err" `
        -PassThru -WindowStyle Hidden
    Write-Log "已发起 adb install (PID=$($installProc.Id))，请在手机端留意安全检测/确认弹窗。"
}

$deadline = if ($DurationSeconds -gt 0) {
    (Get-Date).AddSeconds($DurationSeconds)
} else {
    (Get-Date).AddMinutes($MaxMinutes)
}

$lastTapKey  = ""
$lastTapTime = [datetime]::MinValue
$installExitedAt = $null
$dumpFailCount = 0
$packageUpdated = $false
$updatedAt = $null
$finished = $false

while ((Get-Date) -lt $deadline) {

    $state = (Invoke-AdbText get-state).Trim()
    if ($state -ne "device") {
        Write-Log "手机断开，等待重连..." "WARN"
        Start-Sleep -Seconds 2
        continue
    }

    $focus = Get-FocusedPackage
    $nodes = Get-UiNodes

    if (-not $nodes) {
        # 安全扫描页 / FLAG_SECURE 窗口可能无法导出 UI 层级，周期性截图便于排查
        $dumpFailCount++
        if ($dumpFailCount % 10 -eq 1) {
            Write-Log "UI 层级读取失败（可能正在安全扫描，或该页面禁止读取），已截图存档。" "WARN"
            Save-Screenshot "dump_fail"
        }
    } else {
        $dumpFailCount = 0
    }

    if ($nodes -and $nodes.Count -gt 0) {
        $btn = Select-InstallButton -Nodes $nodes -FocusPkg $focus
        if ($btn) {
            $key = "{0}@{1},{2}" -f $btn.Text, $btn.X, $btn.Y
            $sinceLast = ((Get-Date) - $lastTapTime).TotalSeconds

            if ($key -ne $lastTapKey -or $sinceLast -gt 6) {
                Write-Log ("识别到按钮『{0}』 坐标({1},{2}) 前台={3}" -f $btn.Text, $btn.X, $btn.Y, $(if ($focus) { $focus } else { "?" }))
                Save-Screenshot "before_tap"

                if (-not $DryRun) {
                    $ok = Tap-At -X $btn.X -Y $btn.Y
                    if ($ok) {
                        Write-Log "已点击『$($btn.Text)』"
                    }
                } else {
                    Write-Log "DryRun 模式，跳过实际点击" "WARN"
                }

                $lastTapKey  = $key
                $lastTapTime = Get-Date
                Start-Sleep -Milliseconds 2500
                continue
            }
        }
    }

    # 覆盖安装时旧包在整个安装过程中都存在，不能仅凭“包已安装”判定完成。
    # 以 lastUpdateTime 变化作为“安装已生效”的信号（仅记录；有 install 进程时仍等其退出）。
    if ($Package -and -not $packageUpdated) {
        $nowUpdate = Get-PackageUpdateTime $Package
        if ($nowUpdate -and (-not $baselineUpdate -or $nowUpdate -gt $baselineUpdate)) {
            $packageUpdated = $true
            $baseText = if ($baselineUpdate) { $baselineUpdate.ToString("HH:mm:ss") } else { "无" }
            Write-Log "检测到 $Package 更新时间变化（$baseText -> $($nowUpdate.ToString('HH:mm:ss'))），安装已生效，继续处理完成页。"
        }
    }

    # 仅监控模式（没有 adb install 进程）：更新时间变化后再留 8 秒点掉“完成”页
    if (-not $installProc -and $packageUpdated) {
        if (-not $updatedAt) { $updatedAt = Get-Date }
        if (((Get-Date) - $updatedAt).TotalSeconds -gt 8) {
            $finished = $true
            break
        }
    }

    # adb install 进程结束后，再监控 12 秒处理“完成/失败”页
    if ($installProc -and $installProc.HasExited) {
        if (-not $installExitedAt) {
            $installExitedAt = Get-Date
            $code = $installProc.ExitCode
            Write-Log "adb install 进程结束，退出码=$code。输出见: $installLog"
            if (Test-Path "$installLog.err") {
                $errText = (Get-Content "$installLog.err" -Raw -ErrorAction SilentlyContinue)
                if ($errText) { Write-Log "install stderr: $errText" "WARN" }
            }
        }
        if (((Get-Date) - $installExitedAt).TotalSeconds -gt 12) {
            $finished = $true
            break
        }
    }

    Start-Sleep -Milliseconds $IntervalMs
}

if (-not $finished) {
    Write-Log "达到运行时限，助手退出（可重新运行）。" "WARN"
} else {
    Write-Log "=== 自动安装助手结束 ==="
}

# 收尾：若 install 进程仍在（超时），不强制杀掉，保留现场供排查
if ($installProc -and -not $installProc.HasExited) {
    Write-Log "注意：adb install 仍在等待手机端确认，进程保留 (PID=$($installProc.Id))。" "WARN"
}
