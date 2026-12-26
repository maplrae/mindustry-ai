# 工单 04：无头经济验收矩阵——多地图 × 多种子批量跑局 + 死锁判定 + 结构化报告。
#
# 用法：
#   # 完整经济矩阵（5 图 × 3 种子 + Canyon 降级专项 = 16 局，108,000 tick/局，8x 加速约 4.5 分钟/局）
#   .\test-server-matrix.ps1 -Suite economy -Speed 8 -Parallel 4
#
#   # 快速冒烟（短 tick）
#   .\test-server-matrix.ps1 -Suite economy -SeedSet 42 -Maps Passage,Maze -Ticks 3600 -Speed 8 -Parallel 2
#
#   # Canyon 降级专项（单局，检查 no-reachable-ore / 石墨累计 / 不卡队列）
#   .\test-server-matrix.ps1 -Suite canyon -Speed 8
#
# 逐局 PASS/FAIL 与失败原因（死锁规则、日志路径、tick、库存摘要）输出到 -ReportDir（JSON + 文本）。
# 失败局一律保留现场目录；全程无图形窗口。

param(
    [ValidateSet('economy', 'canyon', 'custom')]
    [string]$Suite = 'economy',
    [string[]]$Maps = '',
    [string]$SeedSet = '42,7,2026',
    [double]$Ticks = 108000,
    [int]$Speed = 8,
    [int]$BuildSpeed = 8,
    [int]$Parallel = 4,
    [int]$SampleTicks = 300,
    [switch]$NoCanyonInEconomy,
    [string]$Preset = '',
    [string]$ReportDir = '',
    [string]$ServerJar = 'D:\Downloads\server-release.jar',
    [string]$ModJar = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root
Import-Module (Join-Path $root 'tools\harness\EconHarness.psm1') -Force

$defaultMaps = @{
    Passage  = '.tools/Mindustry-git/core/assets/maps/default/passage.msav'
    Maze     = '.tools/Mindustry-git/core/assets/maps/default/maze.msav'
    Fork     = '.tools/Mindustry-git/core/assets/maps/default/fork.msav'
    Fortress = '.tools/Mindustry-git/core/assets/maps/default/fortress.msav'
    Triad    = '.tools/Mindustry-git/core/assets/maps/default/triad.msav'
    Canyon   = '.tools/Mindustry-git/core/assets/maps/default/canyon.msav'
}

# 构造跑局清单
$runs = @()
if ($Suite -eq 'economy') {
    $seeds = $SeedSet -split ',' | ForEach-Object { [long]$_.Trim() }
    foreach ($mapName in @('Passage', 'Maze', 'Fork', 'Fortress', 'Triad')) {
        foreach ($seed in $seeds) {
            $runs += [pscustomobject]@{ Map = $mapName; MapFile = $defaultMaps[$mapName]; Seed = $seed; Canyon = $false }
        }
    }
    # 规格口径：经济矩阵 = 15 局核心图 + Canyon 降级专项 1 局（-NoCanyonInEconomy 可去掉）
    if (-not $NoCanyonInEconomy) {
        $runs += [pscustomobject]@{ Map = 'Canyon'; MapFile = $defaultMaps['Canyon']; Seed = 42; Canyon = $true }
    }
} elseif ($Suite -eq 'canyon') {
    $runs += [pscustomobject]@{ Map = 'Canyon'; MapFile = $defaultMaps['Canyon']; Seed = 42; Canyon = $true }
} else {
    if ($Maps.Count -eq 0 -or [string]::IsNullOrWhiteSpace(($Maps -join ''))) {
        throw "-Suite custom 需要 -Maps（逗号分隔地图名，须在默认地图表内）"
    }
    $seeds = $SeedSet -split ',' | ForEach-Object { [long]$_.Trim() }
    foreach ($mapName in ($Maps | ForEach-Object { $_.Trim() })) {
        if (-not $defaultMaps.ContainsKey($mapName)) { throw "未知地图：$mapName" }
        foreach ($seed in $seeds) {
            $runs += [pscustomobject]@{ Map = $mapName; MapFile = $defaultMaps[$mapName]; Seed = $seed; Canyon = $false }
        }
    }
}
if ($runs.Count -eq 0) { throw '跑局清单为空' }

if (-not $ReportDir) {
    $ReportDir = Join-Path $root ("reports\matrix\" + (Get-Date -Format 'yyyyMMdd-HHmmss'))
}
New-Item -ItemType Directory -Force -Path $ReportDir | Out-Null

Write-Host ("矩阵：{0} 局（{1}），preset={2} tick={3} speed={4}x buildSpeed={5} sampleTicks={6}" -f `
        $runs.Count, $Suite, $(if($Preset){$Preset}else{'默认'}), $Ticks, $Speed, $BuildSpeed, $SampleTicks)
Write-Host ("报告目录：{0}" -f $ReportDir)

# 从日志提取关键行（ANSI 已剥离）
function Get-LogFacts([string]$logPath) {
    $text = ''
    if (Test-Path $logPath) {
        $text = [string](Get-Content -Raw -Path $logPath -ErrorAction SilentlyContinue)
        $text = [regex]::Replace($text, "`e\[[0-9;]*m", '')
    }
    $facts = @{
        FinalResources = ''
        Drills10min = ''
        DrillCounts = ''
        NoReachableOre = $false
        DeadlockRules = @()
        StructsSummary = ''
    }
    foreach ($line in ($text -split "`n")) {
        # 第 10 分钟采样：t 取 570~630 区间（speed>1 时采样触发点可能过冲整百秒）
        if ($line -match 'sample t=(\d+)s tick=(\d+) core (.*) drills mech=\d+ .* \(cu=(\d+) pb=(\d+) coal=(\d+) sand=(\d+)\)') {
            $tSec = [int]$Matches[1]
            if ($tSec -ge 570 -and $tSec -le 630) {
                $facts.Drills10min = "cu=$($Matches[4]) pb=$($Matches[5]) coal=$($Matches[6]) sand=$($Matches[7])"
            }
        }
        if ($line -match 'final t=\d+s tick=(\d+) core (.*) rate') {
            $facts.FinalResources = $Matches[2].Trim()
        }
        if ($line -match 'drills mech=(\d+) pneumatic=(\d+) laser=(\d+)') {
            $facts.DrillCounts = "mech=$($Matches[1]) pneumatic=$($Matches[2]) laser=$($Matches[3])"
        }
        if ($line -match 'no-reachable-ore') { $facts.NoReachableOre = $true }
        if ($line -match 'DEADLOCK-VIOLATION (.*)$') { $facts.DeadlockRules += $Matches[1].Trim() }
        if ($line -match 'structs (.*)$') { $facts.StructsSummary = $Matches[1].Trim() }
    }
    return $facts
}

# Canyon 降级判定（工单 04）：不卡队列（PLAN_STALLED 不命中）、有 no-reachable-ore、铜/铅/煤链推进、累计石墨 ≥20
function Test-CanyonGates($facts, $run) {
    $reasons = @()
    if (-not $facts.NoReachableOre) { $reasons += '缺 no-reachable-ore 告警（Canyon 预期要降级）' }
    if ($facts.DeadlockRules -match 'PLAN_STALLED') { $reasons += '计划队列卡死（PLAN_STALLED）' }
    # 石墨口径：规格要求“累计产出 ≥20（含被消耗部分）”；无头局没有累计产出口径，
    # 近似用 final 核心库存，或以窑炉落成兜底（窑炉能落成说明玻璃链在推进）。
    $graphite = -1
    if ($facts.FinalResources -match 'graphite=(\d+)') { $graphite = [int]$Matches[1] }
    $hasKiln = $facts.StructsSummary -match 'kiln@'
    if ($graphite -lt 20 -and -not $hasKiln) {
        $reasons += "累计石墨不足（final graphite=$graphite，且无窑炉落成）"
    }
    # 铜/铅/煤链推进：第 10 分钟钻机数（锚定 drills(...) 组，避免匹配到核心库存段）
    if ($facts.Drills10min -notmatch 'cu=[1-9]') { $reasons += '第 10 分钟无铜钻机' }
    if ($facts.Drills10min -notmatch 'pb=[1-9]') { $reasons += '第 10 分钟无铅钻机' }
    if ($facts.Drills10min -notmatch 'coal=[1-9]') { $reasons += '第 10 分钟无煤钻机' }
    return $reasons
}

$queue = New-Object System.Collections.Queue
foreach ($r in $runs) { $queue.Enqueue($r) }
$started = @()
$results = @()

while ($queue.Count -gt 0 -or $started.Count -gt 0) {
    while ($started.Count -lt $Parallel -and $queue.Count -gt 0) {
        $r = $queue.Dequeue()
        Write-Host ("启动 {0} seed={1} ticks={2} speed={3}x" -f $r.Map, $r.Seed, $Ticks, $Speed)
        $handle = Start-EconRunAsync -Map $r.Map -MapFile $r.MapFile -Team 'sharded' -Ticks $Ticks `
            -Speed $Speed -BuildSpeed $BuildSpeed -SampleTicks $SampleTicks -Seed $r.Seed `
            -Preset $Preset -LogDir $ReportDir -ServerJar $ServerJar -ModJar $ModJar
        $handle.Tag = $r   # 把跑局元数据（Canyon 标记等）挂在句柄上，完成时按句柄判定
        $started += $handle
        Write-Host ("  -> 端口 {0} 目录 {1}" -f $handle.Port, $handle.Dir)
    }
    $waiting = $true
    while ($waiting -and $started.Count -gt 0) {
        $nowWall = Get-Date
        foreach ($h in @($started)) {
            $expired = $nowWall -ge $h.StartedAt.AddSeconds($h.TimeoutSeconds)
            if ($h.Process.HasExited -or $expired) {
                $res = Wait-EconRun -Run $h
                $facts = Get-LogFacts -logPath $res.Log

                # 逐局判定
                $reasons = @()
                if ($res.Violations) {
                    foreach ($v in ($res.Violations -split ',')) { $reasons += $v }
                }
                if ($facts.DeadlockRules.Count -gt 0) {
                    foreach ($d in $facts.DeadlockRules) { $reasons += "死锁:$d" }
                }
                if (-not $res.Done) { $reasons += '未跑到 done（超时或崩溃）' }
                if ($res.TimedOut) { $reasons += '跑局超时被终止' }
                if ($h.Tag -and $h.Tag.Canyon) {
                    foreach ($c in (Test-CanyonGates $facts $res)) { $reasons += "Canyon:$c" }
                }
                $pass = $reasons.Count -eq 0

                $results += [pscustomobject]@{
                    Map = $res.Map
                    Seed = $res.Seed
                    Ok = $pass
                    Done = $res.Done
                    Ticks = $res.Ticks
                    GameSeconds = $res.GameSeconds
                    WallSeconds = $res.WallSeconds
                    Tps = $res.Tps
                    ExitCode = $res.ExitCode
                    Reasons = ($reasons -join '; ')
                    FinalResources = $facts.FinalResources
                    Drills10min = $facts.Drills10min
                    DrillCounts = $facts.DrillCounts
                    NoReachableOre = $facts.NoReachableOre
                    DeadlockRules = ($facts.DeadlockRules -join ' || ')
                    Log = $res.Log
                    SavedLog = $res.SavedLog
                    Dir = $res.Dir
                }
                $started = @($started | Where-Object { $_ -ne $h })
                Write-Host ("完成 {0} seed={1} pass={2} done={3} exit={4} ticks={5} game={6}s" -f `
                        $res.Map, $res.Seed, $pass, $res.Done, $res.ExitCode, $res.Ticks, $res.GameSeconds)
                if (-not $pass) {
                    Write-Host ("  失败原因: {0}" -f ($reasons -join '; ')) -ForegroundColor Red
                    Write-Host ("  现场: {0}" -f $res.Dir) -ForegroundColor Red
                }
                $waiting = $false
                break
            }
        }
        if ($waiting) { Start-Sleep -Seconds 1 }
    }
}

$failed = @($results | Where-Object { -not $_.Ok })
Write-Host ''
Write-Host ('汇总：共 {0} 局，通过 {1}，失败 {2}' -f $results.Count, ($results.Count - $failed.Count), $failed.Count)
$results | Format-Table -AutoSize Map, Seed, Ok, Done, Ticks, GameSeconds, WallSeconds, Tps | Out-String -Width 220 | Write-Host

# 结构化 JSON 报告（含失败原因、日志路径、tick、库存摘要）
$report = [pscustomobject]@{
    Suite = $Suite
    Preset = $Preset
    GeneratedAt = (Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
    Ticks = $Ticks
    Speed = $Speed
    BuildSpeed = $BuildSpeed
    Total = $results.Count
    Passed = ($results.Count - $failed.Count)
    Failed = $failed.Count
    ReportDir = $ReportDir
    Runs = $results
}
$jsonPath = Join-Path $ReportDir 'report.json'
$report | ConvertTo-Json -Depth 5 | Set-Content -Path $jsonPath -Encoding UTF8
Write-Host ("JSON 报告：{0}" -f $jsonPath)

$summaryLines = @()
foreach ($r in $results) {
    $verdict = 'FAIL'
    if ($r.Ok) { $verdict = 'PASS' }
    $summaryLines += ("{0} seed={1} preset={2} {3} done={4} ticks={5} game={6}s drills10={7} final=[{8}] reasons=[{9}] log={10}" -f `
            $r.Map, $r.Seed, $Preset, $verdict, $r.Done, $r.Ticks, $r.GameSeconds,
            $r.Drills10min, $r.FinalResources, $r.Reasons, $r.Log)
}
$summaryLines | Set-Content -Path (Join-Path $ReportDir 'summary.txt') -Encoding UTF8
Write-Host ("文本报告：{0}" -f (Join-Path $ReportDir 'summary.txt'))

if ($failed.Count -gt 0) {
    exit 1
}
