param(
    [string]$Map = "Testing_Grounds",
    [string]$MapFile = ".tools/Mindustry-git/core/assets/maps/serpulo/testingGrounds.msav",
    [string]$Team = "sharded",
    [int]$Seconds = 120,
    [int]$BuildSpeed = 8,
    [long]$Seed = -1,
    [switch]$Dump,
    [switch]$NoCoreUnit,
    [string]$Role = "",
    [float]$RoleDisableAt = 0,
    [string]$Preset = "",
    [string]$ServerJar = "D:\Downloads\server-release.jar"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

if(-not (Test-Path $ServerJar)){
    throw "找不到服务器 jar：$ServerJar"
}
if(-not (Test-Path $MapFile)){
    throw "找不到地图文件：$MapFile"
}

$serverJar = (Resolve-Path $ServerJar).Path
$mapFile = (Resolve-Path $MapFile).Path

$jar = Get-ChildItem "dist\mindustry-ai-*-desktop.jar" |
    Sort-Object LastWriteTime |
    Select-Object -Last 1
if($null -eq $jar){
    throw "dist/ 里没有 mod jar，请先运行 .\build.ps1"
}

# 每次测试用独立目录：两个测试同时跑时不会抢同一个 server.log。
$dir = Join-Path $env:TEMP "mindustry-ai-server-test-$([DateTime]::Now.ToString('MMdd-HHmmss'))"
New-Item -ItemType Directory -Force "$dir\config\mods", "$dir\config\maps" | Out-Null

# 只留最近 3 次，避免临时目录越积越多。
Get-ChildItem $env:TEMP -Directory -Filter "mindustry-ai-server-test-*" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending |
    Select-Object -Skip 3 |
    ForEach-Object { Remove-Item $_.FullName -Recurse -Force -ErrorAction SilentlyContinue }

Copy-Item $jar.FullName "$dir\config\mods\$($jar.Name)" -Force
Copy-Item $mapFile "$dir\config\maps\" -Force

Write-Host "服务器：$serverJar"
Write-Host "地图：$Map（$mapFile）"
Write-Host "队伍：$Team，测试时长：${Seconds} 游戏秒（$($Seconds * 60) tick），建造倍速：$BuildSpeed，种子：$(if($Seed -ge 0){ $Seed }else{ '随机' })"

# 随机图的矿脉每次加载都不一样；-Seed N 固定 Mathf.rand 让同一张图复现同一份矿脉。
$jvmArgs = @(
    "-Dfile.encoding=UTF-8",
    "-Dmindustryai.serverTest=true",
    "-Dmindustryai.test.team=$Team",
    "-Dmindustryai.test.ticks=$($Seconds * 60)",
    "-Dmindustryai.test.buildSpeed=$BuildSpeed",
    "-Dmindustryai.test.dump=$($Dump.IsPresent.ToString().ToLower())"
)
if($Seed -ge 0){
    $jvmArgs += "-Dmindustryai.test.seed=$Seed"
}
# 默认预置一台核心原生 Beta 作为测试布景（见 docs/testing.md）；-NoCoreUnit 用来观察无 builder 的真实行为。
$jvmArgs += "-Dmindustryai.test.coreUnit=$(( -not $NoCoreUnit).ToString().ToLower())"
# 工单 02：-Role enemy|duel 通过正常 RoleManager 开关驱动对应角色并断言三项原版 AI 规则全程为 false。
if($Role){ $jvmArgs += "-Dmindustryai.test.role=$Role" }
if($RoleDisableAt -gt 0){ $jvmArgs += "-Dmindustryai.test.roleDisableAt=$RoleDisableAt" }
if($Preset){ $jvmArgs += "-Dmindustryai.test.preset=$Preset" }

# 服务器的数据目录固定是「当前工作目录/config」，所以必须在临时目录里启动，
# 否则它会去读项目根目录下的 config，找不到地图和 mod。
# 工单 03：每次用独立端口（避免 6567 冲突）；时长按 state.tick 计（Seconds × 60 tick）。
$port = 6567
$portListener = $null
try {
    $candidates = @(6567, 6568, 6569, 6570, 6571, 6572, 6573, 6574, 6575, 6576)
    foreach ($candidate in $candidates) {
        try {
            $portListener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $candidate)
            $portListener.Start(); $portListener.Stop(); $port = $candidate; break
        } catch { if ($portListener) { try { $portListener.Stop() } catch { } } }
    }
} catch { }
$serverArgs = "config port $port,host $Map survival"
Push-Location $dir
try{
    & java @jvmArgs -jar $serverJar $serverArgs *> "$dir\server.log"
    $exit = $LASTEXITCODE
}finally{
    Pop-Location
}
Write-Host "服务器退出码：$exit"
Write-Host "日志：$dir\server.log"
Get-Content "$dir\server.log" | Select-String -Pattern "\[aimining\]|\[mindustry-ai\].*规划|Exception|ERROR"
if(Select-String -Path "$dir\server.log" -Pattern "FAIR-BUILDER-VIOLATION" -Quiet){
    Write-Host "公平工程单位自检失败：正式路径出现新 Poly（见 FAIR-BUILDER-VIOLATION）"
    exit 1
}
if(Select-String -Path "$dir\server.log" -Pattern "VANILLA-AI-VIOLATION" -Quiet){
    Write-Host "原版 AI 关闭自检失败：接管队伍期间 rtsAi/buildAi/aiCoreSpawn 出现过 true（见 VANILLA-AI-VIOLATION）"
    exit 1
}
if(Select-String -Path "$dir\server.log" -Pattern "VANILLA-AI-RESTORE-VIOLATION" -Quiet){
    Write-Host "原版 AI 恢复自检失败：-RoleDisableAt 关闭角色后规则未恢复到接管前快照（见 VANILLA-AI-RESTORE-VIOLATION）"
    exit 1
}
if(Select-String -Path "$dir\server.log" -Pattern "DEADLOCK-VIOLATION" -Quiet){
    Write-Host "死锁/假死自检失败：命中工单 04 的 5 条一票否决判定之一（见 DEADLOCK-VIOLATION）"
    exit 1
}
