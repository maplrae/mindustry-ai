# 0.4.7 离线分析录制与存档：不启动 Mindustry 进程。
#
# 用法：
#   .\analyze-recordings.ps1
#   .\analyze-recordings.ps1 -Recordings D:\path\to\recorder -Saves D:\path\to\saves
#
# 只读：不会修改录制/存档，也不会写入游戏目录；编译产物放在 build\analyze。
# 任一文件解析失败时退出码为 1。

param(
    [string]$Recordings = 'D:\xiaorui\mindustry\mindustry-recorder',
    [string]$Saves = 'D:\xiaorui\mindustry\saves'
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

$outputDir = Join-Path $root 'build\analyze'
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

$source = Join-Path $root 'tools\ai-test\RecordingAnalyzer.java'
[Console]::WriteLine("Compile RecordingAnalyzer -> build/analyze")
& $javac -encoding UTF-8 -d $outputDir $source
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir RecordingAnalyzer $Recordings $Saves
exit $LASTEXITCODE
