# 复盘 08：经济核心改动后的基线冒烟（快、可判定，弥补离线测试对 ai/ 包的盲区）。
#
# 背景：工单 08 曾把"矿线预算加 30 底线"写错导致钻机满仓死锁，且随 ecea935 提交过——
# test-ai.ps1 全绿对此无感（ai/ 包不参与离线编译）。本脚本跑一局固定的无头经济局，
# 把 final 采样行的关键数字与 docs/baseline-econ.md 里登记的基线对比，回归即 FAIL。
#
# 用法：
#   .\smoke-econ.ps1                      # 默认 Passage / seed 42 / 600 游戏秒 @8x（约 90s 墙钟）
#   .\smoke-econ.ps1 -UpdateBaseline      # 行为变化是有意的时，更新基线文件（需在提交说明里写明）
#   .\smoke-econ.ps1 -Expect "smelters>=2" # 显式断言本次运行要达到的数字（票面/行为变化验收）
#
# 输出：逐项对比 PASS/FAIL；任一项超出容差即退出码 1。

param(
    [string]$Map = "Passage",
    [string]$MapFile = ".tools/Mindustry-git/core/assets/maps/default/passage.msav",
    [long]$Seed = 42,
    [double]$Ticks = 36000,
    [int]$Speed = 8,
    # 钻机/传送带数允许的向下容差：低太多 = 建造回归；上不设限（多建不算回归）。
    [int]$Tolerance = 1,
    # 复盘 10 / #5：基线只防"变少"（下界），防不了"该变多却没变多"。要验收"达到目标台数"
    # 这类上界目标时用 -Expect 显式声明，逗号分隔，支持 >= 与 <=（例：-Expect "smelters>=2,presses>=1"）。
    [string]$Expect = "",
    [switch]$UpdateBaseline
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root
$baselineFile = Join-Path $root "docs\baseline-econ.md"

if (-not (Test-Path (Join-Path $root "build\libs"))) {
    Write-Host "先构建：.\build.ps1" -ForegroundColor Yellow
    .\build.ps1 | Out-Null
}

Write-Host ("smoke-econ：{0} seed={1} ticks={2} speed={3}x" -f $Map, $Seed, $Ticks, $Speed)
.\harness-econ.ps1 -Map $Map -MapFile $MapFile -Seed $Seed -Ticks $Ticks -Speed $Speed -Team sharded
# harness-econ 失败时会自己 exit 1 且脚本会因 $ErrorActionPreference 停不下来（它是独立 pwsh 进程），
# 这里以"日志目录 + final 采样行"为成败判据（比退出码更直接）。

# 找最新一局的 server.log（harness-econ 把日志写在 %TEMP%\mindustry-ai-harness-<Map>-<hash>\server.log）
$logDir = Get-ChildItem $env:TEMP -Directory -Filter "mindustry-ai-harness-$Map-*" |
    Sort-Object LastWriteTime | Select-Object -Last 1
if ($null -eq $logDir) { throw "找不到无头局日志目录（mindustry-ai-harness-$Map-*）" }
$log = Join-Path $logDir.FullName "server.log"
$lines = [System.IO.File]::ReadAllLines($log)

# final 采样行：日志在字段值中间穿插 ANSI 色码（如 final\e[0m t=\e[1m600），
# 必须先剥离整行 ANSI 再匹配/抽字段——对原始行连锚点 'final t=' 都对不上。
$ansi = [regex]"`e\[[0-9;]*[A-Za-z]"
$finalLine = ($lines | Where-Object { $ansi.Replace($_, '') -match 'final t=' } | Select-Object -Last 1)
if ($null -eq $finalLine) { throw "日志里没有 final 采样行：$log" }
$finalClean = $ansi.Replace($finalLine, '')
$deadlockLine = ($lines | Where-Object { $ansi.Replace($_, '') -match 'deadlock ok=' } | Select-Object -Last 1)
$deadlockClean = $ansi.Replace($deadlockLine, '')

# 关键建筑快照：structs 行（ServerMiningTest 每采样打一次；`structs -` = 没有任何关键建筑）。
# 复盘 10：压机/熔炉台数此前完全没进冒烟判定——工单 10 把压机从 1 台变 0 台它照样 PASS。
$structClean = ($lines | ForEach-Object { $ansi.Replace($_, '') } |
    Where-Object { $_ -match '\]\s+structs\s+' } | Select-Object -Last 1)
if ($null -eq $structClean) { $structClean = '' }
$presses = ([regex]::Matches($structClean, 'graphite-press@')).Count
$smelters = ([regex]::Matches($structClean, 'silicon-smelter@')).Count

function Get-Field([string]$text, [string]$name) {
    # $name 形如 'mech='（已含等号），不再拼接第二个 '='。
    $m = [regex]::Match($text, ([regex]::Escape($name) + '(-?\d+)'))
    if (-not $m.Success) { return $null }
    return [int]$m.Groups[1].Value
}

$actual = [ordered]@{
 mechDrills   = (Get-Field $finalClean 'mech=')
 cuDrills     = (Get-Field $finalClean '(cu=')
 pbDrills     = (Get-Field $finalClean 'pb=')
 coalDrills   = (Get-Field $finalClean 'coal=')
 sandDrills   = (Get-Field $finalClean 'sand=')
 belts        = (Get-Field $finalClean 'belts=')
 plansAtEnd   = (Get-Field $finalClean 'plans=')
 presses     = $presses
 smelters    = $smelters
}

# 从 final 行抽取 drills 括号内的四矿口径（mech= 可能混入别处；括号内是 DrillBuild dominantItem 计数）
$drillSeg = [regex]::Match($finalClean, '\(cu=(\d+) pb=(\d+) coal=(\d+) sand=(\d+)\)')
if ($drillSeg.Success) {
    $actual.cuDrills   = [int]$drillSeg.Groups[1].Value
    $actual.pbDrills   = [int]$drillSeg.Groups[2].Value
    $actual.coalDrills = [int]$drillSeg.Groups[3].Value
    $actual.sandDrills = [int]$drillSeg.Groups[4].Value
}

$deadlockOk = ($deadlockClean -match 'deadlock ok=true')

# —— 基线文件：docs/baseline-econ.md 里一行 JSON（机器可读）+ 上下文说明（人可读）——
$baselineLine = (Get-Content $baselineFile -Encoding UTF8) | Where-Object { $_ -match '^\s*\{' } | Select-Object -First 1
if ($null -eq $baselineLine) { throw "基线文件里没有 JSON 行：$baselineFile" }
$baseline = $baselineLine | ConvertFrom-Json

if ($UpdateBaseline) {
    $json = $actual | ConvertTo-Json -Compress
    $stamp = (Get-Date).ToString('yyyy-MM-dd HH:mm')
    $content = Get-Content $baselineFile -Raw -Encoding UTF8
    # 基线行必须是纯 JSON（无尾注）：用 -UpdateBaseline 机器替换，说明写进提交信息与上面的人读段落。
    $new = [regex]::Replace($content, '(?m)^\s*\{.*\}\s*$', ('{"updated": "' + $stamp + '", "values": ' + $json + '}'), 1)
    if ($new -eq $content) {
        $content = $content.TrimEnd() + "`n`n" + ('{"updated": "' + $stamp + '", "values": ' + $json + '}' + "`n")
    } else {
        $content = $new
    }
    [System.IO.File]::WriteAllText($baselineFile, $content, (New-Object System.Text.UTF8Encoding($true)))
    Write-Host "基线已更新：$baselineFile"
    Write-Host $json
    exit 0
}

# —— 逐项判定：低于基线 - 容差 = FAIL；高于基线 = 放行（多建不算回归）——
$failed = @()
foreach ($key in @('mechDrills','cuDrills','pbDrills','coalDrills','sandDrills','belts')) {
    $b = [int]$baseline.$key
    $a = [int]$actual.$key
    if ($a -lt ($b - $Tolerance)) {
        $failed += "$key 基线 $b 实际 $a（低于基线 -$Tolerance 容差）"
    } else {
        Write-Host ("  [PASS] {0,-11} 基线 {1,3} 实际 {2,3}" -f $key, $b, $a)
    }
}
# 压机/熔炉台数（复盘 10）：只做下界（低于基线 - 容差 = 回归）。
# Passage 600 秒的基线是 0（加工链还没启动）；加工相关的门槛在票 15 的矩阵里。
foreach ($key in @('presses','smelters')) {
    $b = [int]$baseline.$key
    $a = [int]$actual.$key
    if ($a -lt ($b - $Tolerance)) {
        $failed += "$key 基线 $b 实际 $a（低于基线 -$Tolerance 容差）"
    } else {
        Write-Host ("  [PASS] {0,-11} 基线 {1,3} 实际 {2,3}" -f $key, $b, $a)
    }
}
# plansAtEnd：终局队列必须清空（留着一堆计划 = 线铺一半没钱，工单 08 的死锁模式）
if ($actual.plansAtEnd -gt 6) {
    $failed += "plansAtEnd 基线 0 实际 $($actual.plansAtEnd)（终局队列未清空）"
} else {
    Write-Host ("  [PASS] {0,-11} 基线 0~6 实际 {1,3}" -f 'plansAtEnd', $actual.plansAtEnd)
}
if ($deadlockOk) {
    Write-Host "  [PASS] deadlock     ok=true"
} else {
    $failed += "deadlock 判定未通过：$deadlockLine"
}

# —— 显式断言（复盘 10 / #5）：基线是"没变少"，-Expect 是"达到了没" ——
# 例：-Expect "smelters>=2,presses>=1"（票面验收"压机/熔炉达目标台数"这类上界目标）。
if ($Expect -ne "") {
    foreach ($clause in ($Expect -split ',')) {
        $c = $clause.Trim()
        if ($c -eq "") { continue }
        if ($c -notmatch '^(\w+)\s*(>=|<=|==)\s*(\d+)$') {
            $failed += "Expect 语法错误：$c（应为 key>=N / key<=N / key==N）"
            continue
        }
        $key = $Matches[1]; $op = $Matches[2]; $want = [int]$Matches[3]
        if (-not $actual.Contains($key)) {
            $failed += "Expect 未知字段：$key（可用：$($actual.Keys -join ', ')）"
            continue
        }
        $got = [int]$actual[$key]
        $ok = switch ($op) {
            '>=' { $got -ge $want }
            '<=' { $got -le $want }
            '==' { $got -eq $want }
        }
        if ($ok) {
            Write-Host ("  [PASS] expect      {0} {1} {2}（实际 {3}）" -f $key, $op, $want, $got)
        } else {
            $failed += "expect 未达成：$key $op $want（实际 $got）"
        }
    }
}

Write-Host ""
if ($failed.Count -gt 0) {
    $hasExpectFail = @($failed | Where-Object { $_ -like 'expect *' }).Count -gt 0
    $hasBaselineFail = @($failed | Where-Object { $_ -notlike 'expect *' }).Count -gt 0
    if ($hasBaselineFail -and $hasExpectFail) {
        Write-Host "SMOKE ECON FAIL：基线回归 + expect 未达成（docs/baseline-econ.md）："
    } elseif ($hasExpectFail) {
        Write-Host "SMOKE ECON FAIL：expect 断言未达成（-Expect 显式声明，与实际运行不符）："
    } else {
        Write-Host "SMOKE ECON FAIL：经济基线回归（与 docs/baseline-econ.md 对比）："
    }
    $failed | ForEach-Object { Write-Host "  $_" -ForegroundColor Red }
    Write-Host "  日志: $log"
    exit 1
}
Write-Host "SMOKE ECON PASS：经济基线无回归（drills/belts/plans/deadlock 全部达标）"
