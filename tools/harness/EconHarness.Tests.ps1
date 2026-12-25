# EconHarness 纯函数单测：不启动 java 服务器，只验证日志解析 / 违规识别 / 端口检查 / Wait 结果字段。
# 由 test-ai.ps1 调用；失败时退出码 1。

param()

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Import-Module (Join-Path $PSScriptRoot 'EconHarness.psm1') -Force

$failed = 0
$passed = 0
function Check([string]$name, [bool]$condition) {
    if ($condition) { $script:passed++; Write-Host "  [PASS] $name" }
    else { $script:failed++; Write-Host "  [FAIL] $name" }
}

Write-Host ""
Write-Host "[工单 03：EconHarness 纯函数]"

$tmp = Join-Path $env:TEMP ("econ-harness-test-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $tmp | Out-Null
try {
    # 1. 普通 done 行（带时间戳）解析
    $log1 = Join-Path $tmp 'a.log'
    Set-Content -Path $log1 -Encoding UTF8 -Value @(
        '[12-25-2026 10:00:00] [I] [aimining] start team=sharded map=Passage',
        '[12-25-2026 10:00:10] [I] [aimining] done ticks=1200 gameSeconds=20 wallSeconds=8 speed=4.0 tps=150'
    )
    $r1 = Get-EconRunResult -LogPath $log1
    Check 'done 标记被识别' $r1.Done
    Check 'ticks 解析正确' ($r1.Ticks -eq 1200)
    Check 'gameSeconds 解析正确' ($r1.GameSeconds -eq 20)
    Check 'wallSeconds 解析正确' ($r1.WallSeconds -eq 8)
    Check 'tps 解析正确' ($r1.Tps -eq 150)
    Check '无违规' ($r1.Violations.Count -eq 0)

    # 2. ANSI 颜色码剥离
    $log2 = Join-Path $tmp 'b.log'
    $esc = [char]27
    Set-Content -Path $log2 -Encoding UTF8 -Value @(
        "$esc[1m$esc[94m[I]$esc[0m [aimining] done ticks=600 gameSeconds=10 wallSeconds=3 speed=2.0 tps=120"
    )
    $r2 = Get-EconRunResult -LogPath $log2
    Check 'ANSI 颜色码行也能解析 done' ($r2.Done -and $r2.Ticks -eq 600 -and $r2.Tps -eq 120)

    # 3. 违规标记
    $log3 = Join-Path $tmp 'c.log'
    Set-Content -Path $log3 -Encoding UTF8 -Value @(
        '[aimining] done ticks=1200 gameSeconds=20 wallSeconds=8 speed=4.0 tps=150',
        '[aimining] FAIR-BUILDER-VIOLATION 正式路径出现了新 Poly',
        '[aimining] VANILLA-AI-VIOLATION 接管队伍打开了原版 AI'
    )
    $r3 = Get-EconRunResult -LogPath $log3
    Check '识别 FAIR-BUILDER-VIOLATION' ($r3.Violations -contains 'FAIR-BUILDER-VIOLATION')
    Check '识别 VANILLA-AI-VIOLATION' ($r3.Violations -contains 'VANILLA-AI-VIOLATION')
    Check '未误报 RESTORE-VIOLATION' (-not ($r3.Violations -contains 'VANILLA-AI-RESTORE-VIOLATION'))

    # 4. 缺 done（例如崩溃）→ Done=false
    $log4 = Join-Path $tmp 'd.log'
    Set-Content -Path $log4 -Encoding UTF8 -Value @('[aimining] start team=sharded map=Passage')
    $r4 = Get-EconRunResult -LogPath $log4
    Check '缺 done 时 Done=false 且 Ticks=0' ((-not $r4.Done) -and $r4.Ticks -eq 0)

    # 5. 不存在的日志不抛异常
    $r5 = Get-EconRunResult -LogPath (Join-Path $tmp 'missing.log')
    Check '缺失日志不抛异常' ((-not $r5.Done) -and $r5.Violations.Count -eq 0)

    # 6. Get-FreeTcpPort 返回可绑定端口
    $p = Get-FreeTcpPort -Start 20000 -End 21000
    $okBind = $false
    try {
        $l = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $p)
        $l.Start(); $l.Stop(); $okBind = $true
    } catch { $okBind = $false }
    Check 'Get-FreeTcpPort 返回 20000-21000 内可绑定端口' ($p -ge 20000 -and $p -le 21000 -and $okBind)
} finally {
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

Write-Host ""
Write-Host "EconHarness 结果：通过 $passed，失败 $failed"
if ($failed -gt 0) { exit 1 }
exit 0
