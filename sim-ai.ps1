# 0.4.6 离线战局模拟：不启动 Mindustry 进程。
#
# 用法：
#   .\sim-ai.ps1
#
# 依赖 build/classes 里的 mod 编译产物，用来校验建造阶段表；运行前先执行一次 .\build.ps1。
# 模拟内容：局势建造（双管/散射/补电/补产线）、军队防守/进攻、代打还击/集结/进攻。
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

$classes = Join-Path $root 'build\classes\java\main'
$deps = Join-Path $root '.tools\deps\dependencies-v160.8.jar'
if(-not (Test-Path $classes)){
    throw "找不到 $classes，请先运行 .\build.ps1"
}
if(-not (Test-Path $deps)){
    throw "找不到 $deps"
}

$outputDir = Join-Path $root 'build\sim'
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

$sources = @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\brain') -Filter *.java |
    ForEach-Object { $_.FullName })
$sources += @(Get-ChildItem -Path (Join-Path $root 'tools\ai-test') -Filter *.java |
    ForEach-Object { $_.FullName })

$classpath = "$classes;$deps"
[Console]::WriteLine("Compile $($sources.Count) sources -> build/sim")
& $javac -encoding UTF-8 -cp $classpath -d $outputDir $sources
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp "$outputDir;$classpath" AiSimulation
if($LASTEXITCODE -ne 0){
    exit $LASTEXITCODE
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp "$outputDir;$classpath" AiBattleSimulation
exit $LASTEXITCODE
