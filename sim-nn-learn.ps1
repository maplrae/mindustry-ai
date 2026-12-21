# 0.6.12 神经网络自学习：行为克隆 → DAgger → 小种群自博弈，保存权重到二进制文件。
#
# 用法：
#   .\sim-nn-learn.ps1
#   .\sim-nn-learn.ps1 -Out reports\nn-v2.bin -Fast
#
# 纯 Java，不启动游戏进程；游戏内 /ai nn on 会优先加载 mindustry-ai/nn-v2.bin。

param(
    [string]$Out = "reports\nn-v2.bin",
    [string]$In = "",
    [switch]$Resume,
    [switch]$Fast
)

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

$arguments = @($Out)
if($Resume){
    if(-not $In){
        $In = $Out
    }
    $arguments += @("resume", $In)
}elseif($Fast){
    $arguments += "fast"
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir NnSelfPlay @arguments
exit $LASTEXITCODE
