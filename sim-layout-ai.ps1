# 0.4.11 布局策略对比：规则布局 vs 神经网络布局（不启动 Mindustry 进程）。
#
# 用法：
#   .\sim-layout-ai.ps1
#
# 同一批随机地图、同一套路线规划器，只比较“选哪种摆法”：
# 直达 / 交叉器 / 绕行 / 分配器枢纽。
# 统计成功率、服务设备数、布局成本和决策分布。

param()

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

function Resolve-Tool([string]$name) {
    if($env:JAVA_HOME){
        $candidate = Join-Path $env:JAVA_HOME "bin\$name.exe"
        if(Test-Path $candidate){
            return $candidate
        }
    }
    return $name
}

$javac = Resolve-Tool 'javac'
$java = Resolve-Tool 'java'

$sources = @(
    'src\mindustryai\brain\TinyNetwork.java',
    'src\mindustryai\brain\LayoutPlanner.java',
    'src\mindustryai\brain\LayoutTactics.java',
    'tools\ai-test\LayoutImage.java',
    'tools\ai-test\LayoutAiSimulation.java'
) | ForEach-Object { Join-Path $root $_ }

foreach($source in $sources){
    if(-not (Test-Path $source)){
        throw "找不到 $source"
    }
}

$outputDir = Join-Path $root 'build\layout-ai-sim'
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

& $javac -encoding UTF-8 -d $outputDir $sources
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

$png = Join-Path $root 'reports\layout-network.png'
& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir LayoutAiSimulation $png
exit $LASTEXITCODE
