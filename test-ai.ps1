# 离线 AI 逻辑测试：只用 JDK 编译并运行纯 Java 的 brain 包，不启动 Mindustry 游戏进程。
#
# 用法：
#   .\test-ai.ps1                 # 全量（守卫 + AiBrain + NN v2 + EconHarness）
#   .\test-ai.ps1 -Quick          # 只跑静态守卫 + AiBrainTest（复盘 07：提交前 hook 用，跳过 ~10s 的 NN 训练）
#   .\test-ai.ps1 -ShowPass       # 逐条打印 [PASS]（默认只打段落标题/FAIL/汇总，复盘 07）
#
# 覆盖内容：神经网络输出与训练准确率、战术决策（含规则兜底）、传送带 BFS 寻路、单位 A* 寻路。
# 任一用例失败时退出码为 1，方便以后接 CI。

param([switch]$Quick, [switch]$ShowPass)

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
                # 工单 06 复盘：建造行为只看运行时开关/预设，不能再读编译期常量
                # （ModSettings 里只留 @Deprecated 只读兼容字段；热路径引用即 FAIL）。
                if($line -match 'ModSettings\.(MINING_ONLY|MILITARY_ENABLED|PROCESSING_ENABLED|POWER_ENABLED|KILN_ENABLED)\b'){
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
    [Console]::WriteLine("FAIR GUARD PASS：正式路径无 UnitType.spawn / ensureBuilders / 打开原版 AI / 读编译期老开关")
}

# PowerShell 5.1 兼容守卫：仓库所有 *.ps1/*.psm1 必须能在 powershell.exe 5.1 下被解析。
# 中文注释的脚本若无 BOM，5.1 会按系统代码页解码导致语法错误（PWsh 7 不受影响，容易漏掉）。
# 解析失败时先自动补 BOM 再重试一次（编辑器保存常把 BOM 剥掉，本会话已复发多次），仍失败才判 FAIL。
function Invoke-PsParseGuard {
    $bad = @()
    $ps51 = Get-Command 'powershell.exe' -ErrorAction SilentlyContinue
    if($null -eq $ps51){ return }
    $files = @(Get-ChildItem -Path $root -Filter '*.ps1' -File) +
             @(Get-ChildItem -Path (Join-Path $root 'tools') -Filter '*.ps1' -File -Recurse -ErrorAction SilentlyContinue) +
             @(Get-ChildItem -Path (Join-Path $root 'tools') -Filter '*.psm1' -File -Recurse -ErrorAction SilentlyContinue)
    $utf8Bom = New-Object System.Text.UTF8Encoding($true)
    $autoFixed = @()
    for($pass = 1; $pass -le 2; $pass++){
        $bad = @()
        foreach($f in $files){
            $out = & $ps51.Source -NoProfile -Command "`$e=`$null; [System.Management.Automation.Language.Parser]::ParseFile('$($f.FullName.Replace("'","''"))',[ref]`$null,[ref]`$e) | Out-Null; if(`$e.Count -gt 0){ (`$e | ForEach-Object { `$_.Message }) -join '; ' }" 2>&1
            if($out){
                if($pass -eq 1 -and ($null -ne ([System.IO.File]::ReadAllBytes($f.FullName)[0]))){
                    $bytes = [System.IO.File]::ReadAllBytes($f.FullName)
                    $hasBom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
                    $text = [System.IO.File]::ReadAllText($f.FullName)
                    if(-not $hasBom -and ($text -match '[^\x00-\x7F]')){
                        [System.IO.File]::WriteAllText($f.FullName, $text, $utf8Bom)
                        $autoFixed += $f.FullName.Substring($root.Length + 1)
                        continue   # 补完 BOM 后重试该文件（第二轮）
                    }
                }
                $bad += "$($f.FullName.Substring($root.Length + 1)): $out"
            }
        }
        if($bad.Count -eq 0 -and $pass -eq 1){ break }  # 第一轮全过就不用第二轮
        if($pass -eq 1 -and $bad.Count -gt 0 -and $autoFixed.Count -eq 0){ break }  # 没有 BOM 可补，直接报错
    }
    if($autoFixed.Count -gt 0){
        [Console]::WriteLine("PS PARSE GUARD 自动修复（补 UTF-8 BOM）：")
        $autoFixed | ForEach-Object { [Console]::WriteLine("  $_") }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("PS PARSE GUARD FAIL：以下脚本在 PowerShell 5.1 下解析失败：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    [Console]::WriteLine("PS PARSE GUARD PASS：全部 *.ps1/*.psm1 在 PowerShell 5.1 下可解析")
}

# 规则 8 静态守卫（复盘 07）：schedule/ 的 public static 方法必须有生产（src/）调用点。
# 只有测试在用的是"死模型"——离线测试会覆盖一份和生产并行的实现，给出虚假覆盖信心。
# 口径：调用点 = src/ 下任意文件（含同包兄弟类）里除声明外的一次引用；只有测试引用即 FAIL。
function Invoke-SchedulePublicGuard {
    $bad = @()
    $scheduleDir = Join-Path $root 'src\mindustryai\schedule'
    if(-not (Test-Path $scheduleDir)){ return }
    $scheduleFiles = Get-ChildItem -Path $scheduleDir -Filter *.java -File
    $allSrc = Get-ChildItem -Path (Join-Path $root 'src') -Filter *.java -File -Recurse
    $cache = @{}
    foreach($f in $allSrc){ $cache[$f.FullName] = Get-Content -Path $f.FullName -Raw -Encoding UTF8 }
    foreach($sf in $scheduleFiles){
        $text = $cache[$sf.FullName]
        foreach($m in ([regex]::Matches($text, '(?m)^\s*public\s+static\s+[\w<>,\[\]\.\s]+?\s(\w+)\s*\('))){
            $name = $m.Groups[1].Value
            $pattern = '(?<![\w])' + [regex]::Escape($name) + '\s*\('
            $total = 0
            foreach($k in $cache.Keys){
                $total += ([regex]::Matches($cache[$k], $pattern)).Count
            }
            if($total -le 1){
                # 声明自己算 1 次调用；没有第二次就是没人用（只有测试在调）
                $bad += "$($sf.Name).$name（src/ 里除声明外没有调用点）"
            }
        }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("SCHEDULE PUBLIC GUARD FAIL：以下 public static 方法只有测试在调用（规则 8）：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    [Console]::WriteLine("SCHEDULE PUBLIC GUARD PASS：schedule/ 的 public static 都有生产调用点")
}

# 三态契约守卫（复盘 08）：组件不能用"队列非空"冒充 BuildState.QUEUED。
# spec:103 的 QUEUED = 本组件**本轮新排**的计划；"队列非空"可能是别的组件排的——
# 冒充会让管线在本组件提前收工、后面的组件永远轮不到（工单 08 评审抓出的 CRITICAL，
# 438 项离线测试全绿都没抓到，因为 ai/ 包不参与离线编译，只能靠静态句法守卫）。
# 口径（固定句法模式，确定性判 FAIL）：
#   a) 同行三元式：plans.isEmpty() ? BuildState.QUEUED ...
#   b) if 块式：if(...!plans.isEmpty()) 内 return BuildState.QUEUED（跨行，用简化括号配对近似）
# 正确写法（before/after 快照对比 plans.size）不匹配以上任一模式。
function Invoke-ComponentStateGuard {
    $bad = @()
    $aiDir = Join-Path $root 'src\mindustryai\ai'
    if(-not (Test-Path $aiDir)){ return }
    foreach($f in (Get-ChildItem -Path $aiDir -Filter *.java -File)){
        $text = Get-Content -Path $f.FullName -Raw -Encoding UTF8
        # a) 同行三元式：queuesEmpty ? QUEUED / : QUEUED（正确写法是 size 对比，不会命中）
        foreach($m in ([regex]::Matches($text, '(?m)^.*plans\.isEmpty\(\)\s*\?[^;\n]*BuildState\.(QUEUED|IDLE).*$'))){
            if($m.Value -match 'BuildState\.QUEUED'){
                $line = ($text.Substring(0, $m.Index) -split "`n").Count
                $bad += "$($f.Name):$line 三元式用 plans.isEmpty() 判 QUEUED（应为 before/after 快照对比）"
            }
        }
        # b) if 块式：if(!team.data().plans.isEmpty()){ ... return BuildState.QUEUED; }
        #    简化配对：从 if 行开始 4 行内出现 return BuildState.QUEUED 即命中。
        $lines = $text -split "`n"
        for($i = 0; $i -lt $lines.Count; $i++){
            if($lines[$i] -notmatch 'if\s*\([^)]*!?\s*\w[\w.]*\.plans\.isEmpty\(\)\s*\)'){ continue }
            for($j = $i; $j -lt [Math]::Min($i + 5, $lines.Count); $j++){
                if($lines[$j] -match 'return\s+BuildState\.QUEUED'){
                    $bad += "$($f.Name):$($i + 1) if(!plans.isEmpty()) 块内 return QUEUED（'队列非空'≠本轮排上了计划）"
                    break
                }
            }
        }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("COMPONENT STATE GUARD FAIL：以下组件用'队列非空'冒充 BuildState.QUEUED（spec:103 应为 before/after 快照对比）：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    [Console]::WriteLine("COMPONENT STATE GUARD PASS：组件三态无'队列非空冒充 QUEUED'句式")
}

# 票面状态守卫（复盘 10）：Status=done 的实施票必须全部验收项勾选。
# 背景：工单 10 两轮评审后，票面 Status 写 done、但 5 项验收里有 2 项仍是 [ ]
# （如实标注了"部分完成"，却没改 Status）——仓库约定（01~09 九张票）都是
# done + 全 [x]，所以"done 且有未勾选项"一定是状态与内容矛盾。
# 口径：读 .scratch/mvp-1.0-build/issues/*.md，Status 行含 done 且正文有 "- [ ]" 即 FAIL。
function Invoke-TicketStatusGuard {
    $bad = @()
    $issuesDir = Join-Path $root '.scratch\mvp-1.0-build\issues'
    if(-not (Test-Path $issuesDir)){ return }
    foreach($f in (Get-ChildItem -Path $issuesDir -Filter *.md -File)){
        $text = Get-Content -Path $f.FullName -Raw -Encoding UTF8
        if($text -notmatch '(?m)^\*\*Status:\*\*\s*done\s*$'){ continue }
        $unchecked = @([regex]::Matches($text, '(?m)^- \[ \].*$'))
        if($unchecked.Count -gt 0){
            $titles = @($unchecked | ForEach-Object { ($_.Value -replace '^- \[ \]\s*', '') -replace '\s*（.*$', '' })
            $bad += "$($f.Name)：Status=done 但有 $($unchecked.Count) 项未勾选（$($titles -join '、')）"
        }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("TICKET STATUS GUARD FAIL：以下实施票 Status=done 但验收项未全部勾选：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    [Console]::WriteLine("TICKET STATUS GUARD PASS：done 的实施票验收项全部勾选")
}

# 未使用 import 守卫（复盘 10）：javac 不报未使用 import，评审在工单 10 里连抓两次
# （新增的 arc.util.Log、以及删掉 heldCopper 后遗留的 mindustry.content.Items）。
# 口径：形如 `import a.b.C;` 的单类 import，去掉 import 行后的正文里没有 `\bC\b` 即 FAIL。
# 排除：静态/通配 import、注解参数里以 @ 开头且同名的情况由 \b 词界自然处理。
function Invoke-UnusedImportGuard {
    $bad = @()
    $srcDir = Join-Path $root 'src'
    if(-not (Test-Path $srcDir)){ return }
    foreach($f in (Get-ChildItem -Path $srcDir -Filter *.java -File -Recurse)){
        $lines = Get-Content -Path $f.FullName -Encoding UTF8
        $body = (($lines | Where-Object { $_ -notmatch '^\s*import\s' }) -join "`n")
        for($i = 0; $i -lt $lines.Count; $i++){
            $line = $lines[$i]
            if($line -notmatch '^\s*import\s+(static\s+)?([\w\.]+)\.(\w+)\s*;'){ continue }
            $name = $Matches[3]
            if($name -eq '*'){ continue }
            # 词界匹配：\bName\b 不会把 fooBar 误判成 Foo。
            if($body -notmatch "\b$([regex]::Escape($name))\b"){
                $bad += "$($f.Name):$($i + 1) 未使用的 import：$($line.Trim())"
            }
        }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("UNUSED IMPORT GUARD FAIL：以下 import 在正文中未被使用：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    [Console]::WriteLine("UNUSED IMPORT GUARD PASS：src/ 无未使用 import")
}

# 票面证据自检（复盘 10 / #2）：票面引用的日志数字必须能从该日志复算出来。
# 背景：工单 10 的票面一度从旧日志抄了"压机 1 台"，而票面引用的那份日志其实是 0 台
# （Spec 轴评审抓到：`Maze-e1ca3b82` 既无 `规划 graphite-press`，dump 里也没有 graphite-press@）。
# 口径：票面写机器可读的一行
#   <!-- evidence: log=<harness 目录名后缀> presses=0 smelters=2 route=4 violations=0 deadlock=true -->
# 守卫读 %TEMP%\mindustry-ai-harness-<log>\server.log，用 Get-EconLogSummary 复算后逐项比对；
# 字段：presses/smelters/route/branch/other/total/violations/deadlock。
# 日志已不在（%TEMP% 被清理）→ SKIP 并提示，不判 FAIL（断言的文字仍留在票面里）。
function Invoke-TicketEvidenceGuard {
    $bad = @()
    $skipped = @()
    $checked = 0
    $issuesDir = Join-Path $root '.scratch\mvp-1.0-build\issues'
    if(-not (Test-Path $issuesDir)){ return }
    Import-Module (Join-Path $root 'tools\harness\EconHarness.psm1') -Force
    $map = @{ presses = 'Presses'; smelters = 'Smelters'; route = 'RouteWarnings';
              branch = 'BranchWarnings'; other = 'OtherWarnings'; total = 'TotalWarnings';
              violations = 'ViolationTotal'; deadlock = 'DeadlockOk' }
    foreach($f in (Get-ChildItem -Path $issuesDir -Filter *.md -File)){
        foreach($line in (Get-Content -Path $f.FullName -Encoding UTF8)){
            if($line -notmatch '<!--\s*evidence:\s*(.+?)\s*-->'){ continue }
            $pairs = @{}
            foreach($m in [regex]::Matches($Matches[1], '(\w+)=([^\s]+)')){
                $pairs[$m.Groups[1].Value] = $m.Groups[2].Value
            }
            if(-not $pairs.ContainsKey('log')){ continue }
            $logPath = Join-Path $env:TEMP ("mindustry-ai-harness-{0}\server.log" -f $pairs['log'])
            if(-not (Test-Path $logPath)){
                $skipped += "$($f.Name)：log=$($pairs['log']) 已不在（跳过）"
                continue
            }
            $checked++
            $s = Get-EconLogSummary -LogPath $logPath
            foreach($k in @($pairs.Keys)){
                if($k -eq 'log'){ continue }
                $prop = $map[$k]
                if(-not $prop){
                    $bad += "$($f.Name)：evidence 有未知字段 '$k'"
                    continue
                }
                $want = $pairs[$k]
                $got = $s.$prop
                if($prop -eq 'DeadlockOk'){
                    $ok = ("$got".ToLower() -eq "$want".ToLower())
                }else{
                    $ok = ([int]$got -eq [int]$want)
                }
                if(-not $ok){
                    $bad += "$($f.Name)：evidence $k=$want 与日志实际 $got 不一致（log=$($pairs['log'])）"
                }
            }
        }
    }
    if($bad.Count -gt 0){
        [Console]::WriteLine("TICKET EVIDENCE GUARD FAIL：票面引用的日志数字与日志实际不一致：")
        $bad | ForEach-Object { [Console]::WriteLine("  $_") }
        exit 1
    }
    foreach($s in $skipped){ [Console]::WriteLine("  [skip] $s") }
    [Console]::WriteLine("TICKET EVIDENCE GUARD PASS：票面证据行与日志一致（$checked 份日志）")
}

# 每次用独立输出目录，避免清理旧目录失败（沙箱/文件占用）导致测试跑不起来。
$outputDir = Join-Path $root ("build\ai-test-" + $PID)
if(Test-Path $outputDir){
    Remove-Item -Recurse -Force $outputDir -ErrorAction SilentlyContinue
}
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
Invoke-FairGuard
Invoke-PsParseGuard
Invoke-SchedulePublicGuard
Invoke-ComponentStateGuard
Invoke-TicketStatusGuard
Invoke-UnusedImportGuard
Invoke-TicketEvidenceGuard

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
# 固定英文诊断：中文 locale 下 javac 的错误输出在管道里会乱码，抓错误更费往返。
& $javac "-J-Duser.language=en" -encoding UTF-8 -d $outputDir $sources
if($LASTEXITCODE -ne 0){
    [Console]::WriteLine("Compile failed, exit code $LASTEXITCODE")
    exit $LASTEXITCODE
}

# 注意：chcp 936 的 Windows 上 JDK 17 默认 file.encoding=GBK，只传 stdout.encoding 不够
# （中文在管道里会乱码、汇总正则匹配不到）；显式 file.encoding=UTF-8 才能稳定输出中文。
$aiBrainOut = & $java "-Dfile.encoding=UTF-8" `
    "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
    "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
    -cp $outputDir AiBrainTest 2>&1
# 复盘 07：默认只打段落标题、[FAIL] 与结论（逐条 [PASS] 一次 ~600 行刷屏；-ShowPass 可看全量）。
# 复盘 08：段落标题行升级为 `[标题] (N 项)`（分节用例数，写票面直接照抄），一并放行。
foreach($line in $aiBrainOut){
    if($ShowPass -or $line -match '^\s*\[FAIL\]' -or $line -match '^\[[^\]]+\]( \(\d+ 项\))?$' -or $line -match '^(结果|结论|NN v2|EconHarness)'){
        [Console]::WriteLine($line)
    }
}
# 解析"结果：通过 N"行，供总用例数汇总。
$aiTotal = 0
foreach($line in ($aiBrainOut | Where-Object { $_ -match '结果：通过 (\d+)' })){
    $aiTotal += [int]$Matches[1]
}
if($LASTEXITCODE -ne 0){
    exit $LASTEXITCODE
}

if(-not $Quick){
    & $java "-Dfile.encoding=UTF-8" `
        "-Dstdout.encoding=$([Console]::OutputEncoding.WebName)" `
        "-Dstderr.encoding=$([Console]::OutputEncoding.WebName)" `
        -cp $outputDir NnV2Test | Tee-Object -Variable nnOut | ForEach-Object {
            if($ShowPass -or $_ -match '^\s*\[FAIL\]' -or $_ -match '^\[[^\]]+\]$' -or $_ -match '^(结果|结论|NN v2|EconHarness)'){
                [Console]::WriteLine($_)
            }
        }
    $nnTotal = 0
    foreach($line in ($nnOut | Where-Object { $_ -match '通过 (\d+)，失败' })){
        $nnTotal += [int]$Matches[1]
    }
    if($LASTEXITCODE -ne 0){
        exit $LASTEXITCODE
    }

    # 工单 03 后补：EconHarness 纯函数单测（假对象，不启动 java 服务器）。
    Import-Module (Join-Path $root 'tools\harness\EconHarness.psm1') -Force
    # Write-Host 走信息流，必须用 *>&1 才能捕获并解析计数。
    $harnessOut = & (Join-Path $root 'tools\harness\EconHarness.Tests.ps1') *>&1
    $harnessOut | ForEach-Object { [Console]::WriteLine($_) }
    $harnessTotal = 0
    foreach($line in ($harnessOut | Where-Object { $_ -match '通过 (\d+)，失败' })){
        $harnessTotal += [int]$Matches[1]
    }
    if($LASTEXITCODE -ne 0){
        exit $LASTEXITCODE
    }

    # 复盘 05：总用例数汇总行（写工单/docs 时直接抄这一行，别自己数）。
    $grandTotal = $aiTotal + $nnTotal + $harnessTotal
    [Console]::WriteLine("")
    [Console]::WriteLine("测试用例总数：$grandTotal 项（AiBrain $aiTotal + NN v2 $nnTotal + EconHarness $harnessTotal）")
} else {
    [Console]::WriteLine("")
    [Console]::WriteLine("Quick 结果：AiBrain $aiTotal 项（跳过 NN v2 与 EconHarness；写工单数字请跑全量）")
}
exit 0
