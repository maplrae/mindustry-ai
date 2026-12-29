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

    # 7. 工单 09 / 复盘 09：日志证据汇总（Get-EconLogSummary）
    # 背景：裸 grep '布线失败' 会把 [W] 告警、DEADLOCK-VIOLATION 行、VIOLATION-SUMMARY
    # 行和 deadlock ok= 行混在一起（旧版被写成 61 条，实际 40 条 [W] + 15 条违规）。
    $esc = [char]27
    $log6 = Join-Path $tmp 'summary.log'
    Set-Content -Path $log6 -Encoding UTF8 -Value @(
        "$esc[1m$esc[90m[12-27-2026 07:46:11] $esc[0m$esc[93m[W]$esc[0m [mindustry-ai] $esc[94msharded$esc[0m 连接 graphite-press@116,80 -> 110,83 布线失败：没有可行路线",
        "[12-27-2026 07:46:12] [W] [mindustry-ai] sharded 连接 graphite-press@116,80 -> 110,83 布线失败：没有可行路线",
        "[12-27-2026 07:46:13] [W] [mindustry-ai] sharded coal 从主干分线失败：半径 4 内没有已建成的coal带子（扫描到 0 格带子）",
        "[12-27-2026 07:46:14] [W] [mindustry-ai] sharded 附近无可达矿：sand 连续 34 轮放不下钻机",
        "[12-27-2026 07:46:15] [E] [aimining] DEADLOCK-VIOLATION ROUTE_STORM team=sharded tick=95697 布线失败风暴：label=连接 graphite-press@116,80 -> 110,83 坐标=(110,83) 原因=没有可行路线 30秒内 >4 次",
        "[12-27-2026 07:46:16] [E] [aimining] DEADLOCK-VIOLATION ROUTE_STORM team=sharded tick=96518 布线失败风暴：label=连接 graphite-press@116,80 -> 110,83 坐标=(110,83) 原因=没有可行路线 30秒内 >4 次",
        "[12-27-2026 07:46:17] [E] [aimining] DEADLOCK-VIOLATION PLAN_STALLED team=sharded tick=97000 计划队列卡死",
        "[12-27-2026 07:46:18] [E] [aimining] DEADLOCK-VIOLATION-SUMMARY ROUTE_STORM 布线失败风暴：label=连接 graphite-press@116,80 -> 110,83 坐标=(110,83) 原因=没有可行路线 30秒内 >4 次 || ROUTE_STORM 布线失败风暴：label=连接 graphite-press@116,80 -> 110,83 坐标=(110,83) 原因=没有可行路线 30秒内 >4 次",
        "[12-27-2026 07:46:19] [I] [aimining]   deadlock ok=false rules=ROUTE_STORM 布线失败风暴",
        "[12-27-2026 07:46:20] [I] [aimining] final t=1800s tick=108006 core cu=9 pb=4 coal=3 sand=2 silicon=0 graphite=0 rate cu=0/s"
    )
    $s1 = Get-EconLogSummary -LogPath $log6
    Check '汇总：ANSI 行里的 [W] 告警也被计入（3 条 布线 + 1 条 分线）' ($s1.TotalWarnings -eq 4 -and $s1.RouteWarnings -eq 2 -and $s1.BranchWarnings -eq 1 -and $s1.OtherWarnings -eq 1)
    Check '汇总：[W] 告警计数不含 DEADLOCK-VIOLATION / SUMMARY / deadlock ok= 行' ($s1.RouteWarnings -eq 2 -and $s1.ViolationTotal -eq 3)
    Check '汇总：违规按规则分桶（ROUTE_STORM=2, PLAN_STALLED=1）' ($s1.ViolationCounts['ROUTE_STORM'] -eq 2 -and $s1.ViolationCounts['PLAN_STALLED'] -eq 1)
    Check '汇总：SUMMARY 行不计入违规数' ($s1.ViolationCounts.Count -eq 2 -and $s1.ViolationTotal -eq 3)
    Check '汇总：deadlock 判定取最后一行（ok=false 被识别）' ((-not $s1.DeadlockOk) -and ($s1.DeadlockLine -match 'ok=false'))
    Check '汇总：final 行与核心库存被抽出' ($s1.FinalResources -eq 'cu=9 pb=4 coal=3 sand=2 silicon=0 graphite=0')
    Check '汇总：布线告警首末时刻（留空/取值）' ($s1.RouteWarnFirstAt -eq '12-27-2026 07:46:11' -and $s1.RouteWarnLastAt -eq '12-27-2026 07:46:12')

    # 空/损坏日志不抛异常；没有告警时计数为 0。
    $s2 = Get-EconLogSummary -LogPath (Join-Path $tmp 'missing.log')
    Check '汇总：缺失日志不抛异常且计数归零' ($s2.TotalWarnings -eq 0 -and $s2.ViolationTotal -eq 0 -and -not $s2.DeadlockOk)
    $s3 = Get-EconLogSummary -LogPath $log1
    Check '汇总：只有 done 行的日志没有告警/违规' ($s3.TotalWarnings -eq 0 -and $s3.ViolationTotal -eq 0)

    # 8. 复盘 10：presses/smelters 从 structs 快照行取数（加工链是否真的建起来了）。
    # 背景：工单 10 把压机从 1 台变 0 台，Passage 冒烟完全无感——因为 structs 行没被解析。
    $log7 = Join-Path $tmp 'structs.log'
    Set-Content -Path $log7 -Encoding UTF8 -Value @(
        "[12-29-2026 09:00:00] [I] [aimining]   structs -",
        "[12-29-2026 09:01:00] [I] [aimining]   structs graphite-press@116,80r0[coal=1] en=1 ef=1.00 silicon-smelter@105,86r0[sand=1,coal=3] en=1 ef=1.00",
        "[12-29-2026 09:02:00] [I] [aimining]   structs graphite-press@116,80r0[coal=1] en=1 ef=1.00 silicon-smelter@105,86r0[] en=1 silicon-smelter@104,89r0[] en=1",
        "[12-29-2026 09:02:01] [I] [aimining] final t=600s tick=36000 core cu=1 pb=2 coal=3 sand=4 silicon=5 graphite=0 rate cu=0/s"
    )
    $s4 = Get-EconLogSummary -LogPath $log7
    Check '汇总：presses/smelters 取最后一个 structs 行（1 台压机 + 2 台熔炉）' ($s4.Presses -eq 1 -and $s4.Smelters -eq 2)
    $log8 = Join-Path $tmp 'structs-none.log'
    Set-Content -Path $log8 -Encoding UTF8 -Value @(
        "[12-29-2026 09:00:00] [I] [aimining]   structs -",
        "[12-29-2026 09:02:01] [I] [aimining] final t=600s tick=36000 core cu=1 pb=2 coal=3 sand=4 silicon=5 graphite=0 rate cu=0/s"
    )
    $s5 = Get-EconLogSummary -LogPath $log8
    Check '汇总：structs - 时 presses/smelters 为 0（不把 - 误当建筑）' ($s5.Presses -eq 0 -and $s5.Smelters -eq 0)
} finally {
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

Write-Host ""
Write-Host "EconHarness 结果：通过 $passed，失败 $failed"
if ($failed -gt 0) { exit 1 }
exit 0
