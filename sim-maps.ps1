# 离线地图体检：解析官方源码里的真实地图，检查内置 AI 的建造前提。
#
# 用法：
#   .\sim-maps.ps1                 # 默认扫 .tools\Mindustry-git\core\assets\maps
#   .\sim-maps.ps1 -Dir D:\maps    # 扫指定目录
#
# 只读解析，不启动游戏进程。结果同时写入 reports\map-probe.txt。

param(
    [string]$Dir = ".tools\Mindustry-git\core\assets\maps"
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

if(-not (Test-Path $Dir)){
    throw "地图目录不存在：$Dir"
}

$outputDir = Join-Path $root 'build\map-probe'
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

$sources = Get-ChildItem -Path (Join-Path $root 'tools\map-sim') -Filter *.java |
    ForEach-Object { $_.FullName }

[Console]::WriteLine("Compile $($sources.Count) sources -> build/map-probe")
& $javac -encoding UTF-8 -d $outputDir $sources
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir MapProbe $Dir
exit $LASTEXITCODE
