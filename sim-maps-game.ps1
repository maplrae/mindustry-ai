# 用游戏源码里的读取逻辑离线体检地图（不启动游戏进程）。
#
# 与 sim-maps.ps1 的区别：这里用 SaveIO / SaveVersion / World / Build.validPlace
# 走游戏自己的解析与放置校验，矿点、水面、可建造格与游戏内一致。
#
# 用法：
#   .\sim-maps-game.ps1
#   .\sim-maps-game.ps1 -Dir D:\maps
#   .\sim-maps-game.ps1 -GameJar 'D:\xiaorui\Mindustry.jar'

param(
    [string]$Dir = ".tools\Mindustry-git\core\assets\maps",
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

if(-not (Test-Path $Dir)){
    throw "地图目录不存在：$Dir"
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

$sources = Get-ChildItem (Join-Path $root 'tools\game-map') -Filter *.java |
    ForEach-Object { $_.FullName }
$outputDir = Join-Path $root 'build\game-map'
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
    -cp "$outputDir;$classpath" GameMapProbe $Dir
exit $LASTEXITCODE
