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

# 公平红线静态守卫：正式路径禁止免费生成单位（debug 面板专用入口除外）。
# 官方 spawn 只允许出现在 Actuator.spawnDebugBuilder 与 debug 包里；ServerMiningTest 的
# UnitType.create 是带注释的无头测试布景（mindustryai.test.coreUnit 门控）。
function Invoke-FairGuard {
    $bad = @()
    $formalDirs = @('act', 'ai', 'role', 'observe', 'order', 'llm', 'nn', 'freebuild', 'sim', 'server')
    foreach($dir in $formalDirs){
        $path = Join-Path $root "src\mindustryai\$dir"
        if(-not (Test-Path $path)){ continue }
        Get-ChildItem -Path $path -Filter *.java -Recurse | ForEach-Object {
            $file = $_.FullName
            $rel = $file.Substring($root.Length + 1)
            $lines = Get-Content -Path $file -Encoding UTF8
            for($i = 0; $i -lt $lines.Count; $i++){
                $line = $lines[$i]
                if($line -match '^\s*//' -or $line -match '^\s*\*'){ continue }
                # 允许的唯一 spawn 是 Actuator.spawnDebugBuilder 内部那一行（debug 面板专用）。
                $window = if($i -ge 3){ $lines[($i - 3)..$i] -join ' ' } else { '' }
                $allowDebugSpawn = ($rel -match 'Actuator\.java$') -and ($window -match 'spawnDebugBuilder')
                if($line -match '\.spawn\(' -and -not $allowDebugSpawn){
                    $bad += "${rel}:$($i + 1): $($line.Trim())"
                }
                if($line -match '\bensureBuilders\s*\(' ){
                    $bad += "${rel}:$($i + 1): $($line.Trim())"
                }
                # 工单 02 不变量：启动队伍的原版 AI 三项在正式路径中不得被打开（恢复只走 VanillaAiRules 快照）。
                if($line -match '(rtsAi|buildAi|aiCoreSpawn)\s*=\s*true\b'){
                    $bad += "${rel}:$($i + 1): $($line.Trim())"
                }
                # 工单 04 复盘：String.format 里混 arc Log 的 @ 占位符会让 %d 吃到 String
                # 参数，命中判定时抛 IllegalFormatConversionException 炸掉无头局。
                if($line -match 'String\.format\(' -and $line -match '"[^"]*\b@\b[^"]*"'){
                    $bad += "${rel}:$($i + 1): $($line.Trim())"
                }
            }
        }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("FAIR GUARD FAIL：发现正式路径免费生成单位调用：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    [Console]::WriteLine("FAIR GUARD PASS：正式路径无 UnitType.spawn / ensureBuilders / 打开原版 AI 调用")
}

# PowerShell 5.1 兼容守卫：仓库所有 *.ps1/*.psm1 必须能在 powershell.exe 5.1 下被解析。
# 中文注释的脚本若无 BOM，5.1 会按系统代码页解码导致语法错误（PWsh 7 不受影响，容易漏掉）。
function Invoke-PsParseGuard {
    $bad = @()
    $ps51 = Get-Command 'powershell.exe' -ErrorAction SilentlyContinue
    if($null -eq $ps51){ return }
    $files = @(Get-ChildItem -Path $root -Filter '*.ps1' -File) +
             @(Get-ChildItem -Path (Join-Path $root 'tools') -Filter '*.psm1' -File -Recurse -ErrorAction SilentlyContinue)
    foreach($f in $files){
        $script:__psFile = $f.FullName
        $out = & $ps51.Source -NoProfile -Command "`$e=`$null; [System.Management.Automation.Language.Parser]::ParseFile('$($f.FullName.Replace("'","''"))',[ref]`$null,[ref]`$e) | Out-Null; if(`$e.Count -gt 0){ (`$e | ForEach-Object { `$_.Message }) -join '; ' }" 2>&1
        if($out){
            $bad += "$($f.FullName.Substring($root.Length + 1)): $out"
        }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("PS PARSE GUARD FAIL：以下脚本在 PowerShell 5.1 下解析失败：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    [Console]::WriteLine("PS PARSE GUARD PASS：全部 *.ps1/*.psm1 在 PowerShell 5.1 下可解析")
}

# 每次用独立输出目录，避免清理旧目录失败（沙箱/文件占用）导致测试跑不起来。
$outputDir = Join-Path $root ("build\ai-test-" + $PID)
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir -ErrorAction SilentlyContinue
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
Invoke-FairGuard
Invoke-PsParseGuard

$sources = @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\brain') -Filter *.java |
    ForEach-Object { $_.FullName })
# 操控层的纯逻辑（Order / OrderBus / Squad / SquadManager）也要能离线测试。
$sources += @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\order') -Filter *.java |
    ForEach-Object { $_.FullName })
# 公平工程单位池规则（不含游戏类型依赖）
$sources += Join-Path $root 'src\mindustryai\act\BuilderPoolRules.java'
# 接管队伍的原版 AI 规则不变量（不含游戏类型依赖）
$sources += Join-Path $root 'src\mindustryai\role\VanillaAiRules.java'
# 死锁判定纯状态机（不含游戏类型依赖）
$sources += Join-Path $root 'src\mindustryai\server\DeadlockRules.java'
# 建造调度内核（工单 05：三态/焦点批次/预算/优先级/电力滞回，不含游戏类型依赖）
$sources += @(Get-ChildItem -Path (Join-Path $root 'src\mindustryai\schedule') -Filter *.java |
    ForEach-Object { $_.FullName })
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
if($LASTEXITCODE -ne 0){
    exit $LASTEXITCODE
}

# 工单 03 后补：EconHarness 纯函数单测（假对象，不启动 java 服务器）。
Import-Module (Join-Path $root 'tools\harness\EconHarness.psm1') -Force
& (Join-Path $root 'tools\harness\EconHarness.Tests.ps1')
exit $LASTEXITCODE
