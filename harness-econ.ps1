# 工单 03：无头经济跑局入口（可复用，不启动图形窗口）。
#
# 用法示例：
#   # 默认 30 游戏分钟（108,000 tick），speed=1（30 现实分钟）—— 建议调 -Speed 8 加速
#   .\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 108000 -Speed 8
#
#   # 快速冒烟：10 游戏分钟，加速 4x
#   .\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 36000 -Speed 4
#
#   # 多实例并行（Spec 格式：Map|MapFile|Seed[|Role][|Speed]），互不抢端口/日志/配置
#   .\harness-econ.ps1 -Spec "Passage|.tools/Mindustry-git/core/assets/maps/default/passage.msav|42",
#                            "Maze|.tools/Mindustry-git/core/assets/maps/default/maze.msav|42",
#                            "Fork|.tools/Mindustry-git/core/assets/maps/default/fork.msav|42",
#                            "Fortress|.tools/Mindustry-git/core/assets/maps/default/fortress.msav|42" -Ticks 108000 -Speed 8 -Parallel 4
#
# 输出：每个实例的 Done/Ok/ExitCode/Ticks/GameSeconds/WallSeconds/Tps/Log 路径；任一失败退出码 1。

param(
    [string]$Map = "",
    [string]$MapFile = "",
    [string[]]$Spec = @(),
    [string]$Team = "sharded",
    [double]$Ticks = 108000,
    [int]$Speed = 1,
    [int]$BuildSpeed = 8,
    [long]$Seed = -1,
    [string]$Role = "",
    [double]$RoleDisableAt = 0,
    [string]$Preset = "",
    [switch]$NoCoreUnit,
    [switch]$Dump,
    [string]$LogDir = "",
    [switch]$Clean,
    [int]$Parallel = 0,
    [string]$ServerJar = "D:\Downloads\server-release.jar",
    [string]$ModJar = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root
Import-Module (Join-Path $root "tools\harness\EconHarness.psm1") -Force

# 构造运行清单：-Spec 优先；没有时用 -Map/-MapFile。
$runs = @()
if ($Spec.Count -gt 0) {
    foreach ($s in $Spec) {
        if ([string]::IsNullOrWhiteSpace($s)) { continue }
        $parts = $s -split '\|'
        $m = $parts[0].Trim()
        $f = $parts[1].Trim()
        $sd = if ($parts.Count -ge 3 -and $parts[2].Trim()) { [long]$parts[2].Trim() } else { 42 }
        $rl = if ($parts.Count -ge 4) { $parts[3].Trim() } else { $Role }
        $sp = if ($parts.Count -ge 5 -and $parts[4].Trim()) { [int]$parts[4].Trim() } else { $Speed }
        $runs += [pscustomobject]@{ Map = $m; MapFile = $f; Seed = $sd; Role = $rl; Speed = $sp }
    }
} else {
    if (-not $Map) { $Map = "Passage" }
    if (-not $MapFile) { $MapFile = ".tools/Mindustry-git/core/assets/maps/default/passage.msav" }
    $runs += [pscustomobject]@{ Map = $Map; MapFile = $MapFile; Seed = $Seed; Role = $Role; Speed = $Speed }
}
if ($runs.Count -eq 0) { throw "没有可运行的实例（检查 -Spec / -Map）" }

$limit = if ($Parallel -gt 0) { $Parallel } else { $runs.Count }
$started = @()
$results = @()
$queue = New-Object System.Collections.Queue
foreach ($r in $runs) { $queue.Enqueue($r) }

while ($queue.Count -gt 0 -or $started.Count -gt 0) {
    while ($started.Count -lt $limit -and $queue.Count -gt 0) {
        $r = $queue.Dequeue()
        Write-Host ("启动 {0} seed={1} ticks={2} speed={3}x" -f $r.Map, $r.Seed, $Ticks, $r.Speed)
        $handle = Start-EconRunAsync -Map $r.Map -MapFile $r.MapFile -Team $Team -Ticks $Ticks -Speed $r.Speed `
            -BuildSpeed $BuildSpeed -Seed $r.Seed -Role $r.Role -RoleDisableAt $RoleDisableAt -Preset $Preset `
            -NoCoreUnit:$NoCoreUnit -Dump:$Dump -ServerJar $ServerJar -ModJar $ModJar -LogDir $LogDir -Clean:$Clean
        $started += $handle
        Write-Host ("  -> {0} 端口 {1} 目录 {2}" -f $r.Map, $handle.Port, $handle.Dir)
    }
    # 等待任意一个实例完成（退出或已到超时时刻；超时由 Wait-EconRun 杀进程并记 TimedOut）。
    $waiting = $true
    while ($waiting -and $started.Count -gt 0) {
        $nowWall = Get-Date
        foreach ($h in @($started)) {
            $expired = $nowWall -ge $h.StartedAt.AddSeconds($h.TimeoutSeconds)
            if ($h.Process.HasExited -or $expired) {
                $res = Wait-EconRun -Run $h
                $results += $res
                $started = @($started | Where-Object { $_ -ne $h })
                Write-Host ("完成 {0} seed={1} ok={2} done={3} exit={4} ticks={5} game={6}s wall={7}s tps={8}" -f `
                        $res.Map, $res.Seed, $res.Ok, $res.Done, $res.ExitCode, $res.Ticks,
                        $res.GameSeconds, $res.WallSeconds, $res.Tps)
                if ($res.Violations) { Write-Host ("  违规: {0}" -f $res.Violations) -ForegroundColor Red }
                Write-Host ("  日志: {0}" -f $res.Log)
                $waiting = $false
                break
            }
        }
        if ($waiting) { Start-Sleep -Seconds 1 }
    }
}

$failed = @($results | Where-Object { -not $_.Ok })
Write-Host ""
Write-Host ("汇总：共 {0} 局，通过 {1}，失败 {2}" -f $results.Count, ($results.Count - $failed.Count), $failed.Count)
$results | Format-Table -AutoSize Map, Seed, Port, Ok, Done, ExitCode, Ticks, GameSeconds, WallSeconds, Tps | Out-String -Width 200 | Write-Host
if ($failed.Count -gt 0) {
    foreach ($f in $failed) {
        Write-Host ("失败：{0} seed={1} dir={2} log={3} timedOut={4} violations={5}" -f `
                $f.Map, $f.Seed, $f.Dir, $f.Log, $f.TimedOut, $f.Violations) -ForegroundColor Red
    }
    exit 1
}
