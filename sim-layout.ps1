# 0.4.9 产线布局离线模拟：不启动 Mindustry 进程。
#
# 用法：
#   .\sim-layout.ps1
#
# 只编译纯 Java 的 LayoutPlanner 和对应测试，不依赖游戏 jar。
# 模拟内容：双输入单物品线路、交叉器、避开异类产出面、ASCII 布局渲染。
# 任一检查失败时退出码为 1。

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

$planner = Join-Path $root 'src\mindustryai\brain\LayoutPlanner.java'
$simulation = Join-Path $root 'tools\ai-test\LayoutSimulation.java'
$image = Join-Path $root 'tools\ai-test\LayoutImage.java'
if(-not (Test-Path $planner)){
    throw "找不到 $planner"
}
if(-not (Test-Path $simulation)){
    throw "找不到 $simulation"
}

# 每次用独立输出目录，避免清理旧目录失败（沙箱/文件占用）导致测试跑不起来。
$outputDir = Join-Path $root ("build\layout-sim-" + $PID)
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir -ErrorAction SilentlyContinue
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

& $javac -encoding UTF-8 -d $outputDir $planner $simulation $image
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

$png = Join-Path $root 'reports\layout-scenarios.png'
& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir LayoutSimulation $png
exit $LASTEXITCODE
