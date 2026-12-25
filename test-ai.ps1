# 离线 AI 逻辑测试：只用 JDK 编译并运行纯 Java 的 brain 包，不启动 Mindustry 游戏进程。
#
# 用法：
#   .\test-ai.ps1
#
# 覆盖内容：神经网络输出与训练准确率、战术决策（含规则兜底）、传送带 BFS 寻路、单位 A* 寻路。
# 任一用例失败时退出码为 1，方便以后接 CI。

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

$outputDir = Join-Path $root 'build\ai-test'
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

$sources = @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\brain') -Filter *.java |
    ForEach-Object { $_.FullName })
# 操控层的纯逻辑（Order / OrderBus / Squad / SquadManager）也要能离线测试。
$sources += @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\order') -Filter *.java |
    ForEach-Object { $_.FullName })
# 公平工程单位池规则（不含游戏类型依赖）
$sources += Join-Path $root 'src\mindustryai\act\BuilderPoolRules.java'
# LLM 意图解析（Json / LlmIntent）是纯 Java，同样离线覆盖。
$sources += @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\llm') -Filter *.java |
    ForEach-Object { $_.FullName })
# 0.6.12 神经网络 v2 模块（WorldView / ActionSpace / 多头网络 / 训练 / 门控）同样是纯 Java。
$sources += @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\nn') -Filter *.java |
    ForEach-Object { $_.FullName })
$sources += Join-Path $root 'tools\ai-test\AiBrainTest.java'
$sources += Join-Path $root 'tools\ai-test\NnV2Test.java'

[Console]::WriteLine("Compile $($sources.Count) sources -> build/ai-test")
& $javac -encoding UTF-8 -d $outputDir $sources
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir AiBrainTest
if($LASTEXITCODE -ne 0){
    exit $LASTEXITCODE
}

& $java "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir NnV2Test
exit $LASTEXITCODE
