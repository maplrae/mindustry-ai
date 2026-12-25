# 真实数值战局模拟：加载 Mindustry 内容定义（成本/钻速/配方/发电/传送带），
# 不启动游戏进程、不创建窗口。
#
# 用法：
#   .\sim-game.ps1
#   .\sim-game.ps1 -GameJar 'D:\xiaorui\Mindustry.jar'
#
# 依赖 .tools/deps/dependencies-v160.8.jar 和本地游戏 jar。

param(
    [string]$GameJar = 'D:\xiaorui\Mindustry.jar'
)

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

if(-not (Test-Path $GameJar)){
    throw "找不到游戏 jar：$GameJar"
}

$deps = Join-Path $root '.tools\deps\dependencies-v160.8.jar'
if(-not (Test-Path $deps)){
    throw "找不到依赖 jar：$deps"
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

$sources = Get-ChildItem (Join-Path $root 'tools\game-sim') -Filter *.java |
    ForEach-Object { $_.FullName }
$outputDir = Join-Path $root 'build\game-sim'
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

$classpath = "$GameJar;$deps"
& $javac -encoding UTF-8 -cp $classpath -d $outputDir $sources
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp "$outputDir;$classpath" GameLogicSimulation
exit $LASTEXITCODE

