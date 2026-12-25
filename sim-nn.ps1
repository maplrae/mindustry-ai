# 0.6.13 离线评估：NN v2 vs 旧规则基线，100 局多地图种子（不启动游戏进程）。
#
# 用法：
#   .\sim-nn.ps1
#
# 只编译纯 Java 的 brain / nn / sim 模块，不依赖游戏 jar。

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

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir NnSimulation
exit $LASTEXITCODE
