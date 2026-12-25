# 0.6.12 人类建造逻辑学习：解析 mindustry-recorder 录制 → 微调 NN v2 build 头 → 人类留出准确率 + 对战回归。
#
# 用法：
#   .\sim-nn-human.ps1
#   .\sim-nn-human.ps1 -Records 'D:\xiaorui\mindustry\mindustry-recorder' -Saves 'D:\xiaorui\mindustry\saves'
#   .\sim-nn-human.ps1 -In reports\nn-v2.bin -Out reports\nn-v2-human.bin -Fast
#
# 纯 Java，不启动游戏进程；录制里的钻机矿种来自同局 .msav 存档的矿脉表（缺失时按库存兜底）。

param(
    [string]$Records = "D:\xiaorui\mindustry\mindustry-recorder",
    [string]$Saves = "D:\xiaorui\mindustry\saves",
    [string]$In = "reports\nn-v2.bin",
    [string]$Out = "reports\nn-v2-human.bin",
    [int]$Epochs = 40,
    [float]$Lr = 0.002,
    [int]$Repeat = 4,
    [int]$Synthetic = 800,
    [int]$HoldAnchor = 600,
    [int]$Dagger = 0,
    [int]$Eval = 100,
    [switch]$Fast
)

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

if(-not (Test-Path $Records)){
    throw "录制目录不存在：$Records"
}
if($Fast){
    $Epochs = 20
    $Lr = 0.002
    $Repeat = 3
    $Synthetic = 600
    $HoldAnchor = 300
    $Dagger = 0
    $Eval = 30
}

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

$outputDir = Join-Path $root 'build\nn-sim'
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

$sources = @()
foreach($dir in @('src\mindustryai\brain', 'src\mindustryai\order', 'src\mindustryai\llm', 'src\mindustryai\nn', 'src\mindustryai\sim', 'tools\nn-sim')){
    $sources += @(Get-ChildItem -Path (Join-Path $root $dir) -Filter *.java | ForEach-Object { $_.FullName })
}

[Console]::WriteLine("Compile $($sources.Count) sources -> build/nn-sim")
& $javac -encoding UTF-8 -d $outputDir $sources
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

$savesArg = if($Saves -and (Test-Path $Saves)){ (Resolve-Path $Saves).Path } else { '-' }
$inArg = if($In -and (Test-Path $In)){ (Resolve-Path $In).Path } else { '-' }
$lrText = $Lr.ToString([System.Globalization.CultureInfo]::InvariantCulture)

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir NnHumanTrain $Records $savesArg $inArg $Out $Epochs $lrText $Repeat $Synthetic $HoldAnchor $Dagger $Eval
exit $LASTEXITCODE
