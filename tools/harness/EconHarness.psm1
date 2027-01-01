# 工单 03：无头经济跑局底座（可复用模块）。
#
# 提供：
#   New-HarnessRunDir      创建独立临时目录（config/mods + config/maps）
#   Get-FreeTcpPort        找一个空闲 TCP 端口给 server-release.jar 使用（避免抢 6567）
#   Start-EconRunAsync     启动一个后台无头服务器实例（不阻塞）
#   Wait-EconRun           等待并收集结果（done 标记 / 退出码 / 耗时 / 违规标记）
#   Invoke-EconRun         同步跑一局（Start + Wait）
#
# 约定：
#   - 每个实例有独立 config 目录与独立端口/日志，互不干扰；可同时跑 3–4 个实例。
#   - 计时与采样由 ServerMiningTest 按 Vars.state.tick 完成（-Dmindustryai.test.ticks）。
#   - 全程无图形窗口（官方 server-release.jar headless）。

Set-StrictMode -Version Latest

function Get-FreeTcpPort {
    param([int]$Start = 17100, [int]$End = 27100)
    $rand = New-Object System.Random
    for ($i = 0; $i -lt 80; $i++) {
        $port = $rand.Next($Start, $End)
        $listener = $null
        try {
            $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $port)
            $listener.Start()
            $listener.Stop()
            return $port
        } catch {
            if ($listener) { try { $listener.Stop() } catch { } }
        }
    }
    throw "找不到空闲端口（$Start-$End）"
}

function Resolve-HarnessModJar {
    param([string]$ModJar = "")
    if ($ModJar) {
        if (-not (Test-Path $ModJar)) { throw "找不到 mod jar：$ModJar" }
        return (Resolve-Path $ModJar).Path
    }
    $root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
    $jar = Get-ChildItem (Join-Path $root 'dist') -Filter 'mindustry-ai-*-desktop.jar' -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime | Select-Object -Last 1
    if ($null -eq $jar) { throw 'dist/ 里没有 mod jar，请先运行 .\build.ps1' }
    return $jar.FullName
}

function New-HarnessRunDir {
    param(
        [Parameter(Mandatory = $true)][string]$ModJar,
        [Parameter(Mandatory = $true)][string]$MapFile,
        [string]$Label = 'run'
    )
    $safeLabel = ($Label -replace '[^A-Za-z0-9._-]', '_')
    $dir = Join-Path $env:TEMP ("mindustry-ai-harness-{0}-{1}" -f $safeLabel, [guid]::NewGuid().ToString('N').Substring(0, 8))
    New-Item -ItemType Directory -Force -Path (Join-Path $dir 'config\mods'), (Join-Path $dir 'config\maps') | Out-Null
    Copy-Item $ModJar (Join-Path $dir "config\mods\$(Split-Path -Leaf $ModJar)") -Force
    Copy-Item $MapFile (Join-Path $dir 'config\maps\') -Force
    return $dir
}

function Start-EconRunAsync {
    param(
        [Parameter(Mandatory = $true)][string]$Map,
        [Parameter(Mandatory = $true)][string]$MapFile,
        [string]$Team = 'sharded',
        [double]$Ticks = 108000,
        [int]$Speed = 1,
        [int]$BuildSpeed = 8,
        [int]$SampleTicks = 0,
        [long]$Seed = -1,
        [string]$Role = '',
        [double]$RoleDisableAt = 0,
        [string]$Preset = '',
        [switch]$NoCoreUnit,
        [switch]$Dump,
        [string]$ServerJar = 'D:\Downloads\server-release.jar',
        [string]$ModJar = '',
        [string]$LogDir = '',
        [switch]$Clean
    )
    if (-not (Test-Path $ServerJar)) { throw "找不到服务器 jar：$ServerJar" }
    if (-not (Test-Path $MapFile)) { throw "找不到地图文件：$MapFile" }

    $serverJarFull = (Resolve-Path $ServerJar).Path
    $mapFileFull = (Resolve-Path $MapFile).Path
    $modJarFull = Resolve-HarnessModJar -ModJar $ModJar
    # 每次随机取一个空闲端口（不从 6567 开始），并复核可用性。
    $port = Get-FreeTcpPort
    $tries = 0
    while ($tries -lt 20) {
        $l = $null
        try {
            $l = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $port)
            $l.Start(); $l.Stop(); break
        } catch {
            if ($l) { try { $l.Stop() } catch { } }
            $port = Get-FreeTcpPort
            $tries++
        }
    }

    $dir = New-HarnessRunDir -ModJar $modJarFull -MapFile $mapFileFull -Label $Map
    $stdout = Join-Path $dir 'server.log'
    $stderr = Join-Path $dir 'server.err.log'

    $jvmArgs = @(
        '-Dfile.encoding=UTF-8',
        '-Dstdout.encoding=UTF-8',
        '-Dstderr.encoding=UTF-8',
        '-Xmx1g',
        '-Dmindustryai.serverTest=true',
        "-Dmindustryai.test.team=$Team",
        "-Dmindustryai.test.ticks=$([int64]$Ticks)",
        "-Dmindustryai.test.buildSpeed=$BuildSpeed",
        "-Dmindustryai.test.dump=$($Dump.IsPresent.ToString().ToLower())",
        "-Dmindustryai.test.coreUnit=$(( -not $NoCoreUnit).ToString().ToLower())"
    )
    if ($Speed -gt 1) { $jvmArgs += "-Dmindustryai.test.speed=$Speed" }
    if ($SampleTicks -gt 0) { $jvmArgs += "-Dmindustryai.test.sampleTicks=$SampleTicks" }
    if ($Seed -ge 0) { $jvmArgs += "-Dmindustryai.test.seed=$Seed" }
    if ($Role) { $jvmArgs += "-Dmindustryai.test.role=$Role" }
    if ($RoleDisableAt -gt 0) { $jvmArgs += "-Dmindustryai.test.roleDisableAt=$RoleDisableAt" }
    if ($Preset) { $jvmArgs += "-Dmindustryai.test.preset=$Preset" }

    # 服务器启动命令：config port N,host Map survival —— 独立端口。
    $serverArgs = @("config port $port,host $Map survival")

    $java = 'java'
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME 'bin\java.exe'
        if (Test-Path $candidate) { $java = $candidate }
    }

    $argList = @()
    $argList += $jvmArgs
    $argList += @('-jar', $serverJarFull)
    $argList += $serverArgs

    $proc = Start-Process -FilePath $java -ArgumentList $argList -WorkingDirectory $dir `
        -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru -WindowStyle Hidden

    $expectedWall = [Math]::Ceiling(($Ticks / 60.0) / [Math]::Max(1, $Speed)) + 120
    return [pscustomobject]@{
        Map = $Map
        MapFile = $mapFileFull
        Team = $Team
        Seed = $Seed
        Ticks = $Ticks
        Speed = $Speed
        Port = $port
        Dir = $dir
        Log = $stdout
        ErrLog = $stderr
        Process = $proc
        StartedAt = Get-Date
        TimeoutSeconds = [int]$expectedWall
        LogDir = $LogDir
        Clean = [bool]$Clean
        Role = $Role
        Preset = $Preset
        Tag = ''
    }
}

function Get-EconRunResult {
    param([string]$LogPath)
    $logText = ''
    if ($LogPath -and (Test-Path $LogPath)) {
        $logText = [string](Get-Content -Raw -Path $LogPath -ErrorAction SilentlyContinue)
        # 官方服务端日志带 ANSI 颜色码，匹配前先剥掉。
        # 注意：PowerShell 5.1 不支持 `e 转义（会当字面 e），这里用 [char]27 兼容。
        $esc = [string][char]27
        $logText = [regex]::Replace($logText, "$esc\[[0-9;]*m", '')
    }
    $doneMatch = [regex]::Match($logText, '\[aimining\] done ticks=(\d+) gameSeconds=(\d+) wallSeconds=(\d+) speed=(\d+(?:\.\d+)?) tps=(\d+)')
    $done = $doneMatch.Success
    $violations = @()
    foreach ($marker in @('FAIR-BUILDER-VIOLATION', 'VANILLA-AI-VIOLATION', 'VANILLA-AI-RESTORE-VIOLATION', 'DEADLOCK-VIOLATION')) {
        if ($logText -match [regex]::Escape($marker)) { $violations += $marker }
    }
    return [pscustomobject]@{
        Done = $done
        Ticks = if ($done) { [double]$doneMatch.Groups[1].Value } else { 0 }
        GameSeconds = if ($done) { [double]$doneMatch.Groups[2].Value } else { 0 }
        WallSeconds = if ($done) { [double]$doneMatch.Groups[3].Value } else { 0 }
        Tps = if ($done) { [double]$doneMatch.Groups[5].Value } else { 0 }
        Violations = $violations
    }
}

# 复盘 09：从无头 log 取"证据数字"的唯一口径（票面/文档里引用的告警与违规计数都从这拿）。
# 背景：工单 09 收尾时用裸 grep 数 '布线失败'，把 [W] 告警、DEADLOCK-VIOLATION 行、
# VIOLATION-SUMMARY 行和 deadlock ok= 行混在一起（旧版被写成 61 条，实际是 40 条 [W]
# 告警 + 15 条 ROUTE_STORM 违规），只能事后补一次提交改文档。这里按行分类计数。
function Get-EconLogSummary {
    param([string]$LogPath)

    $warnTotal = 0
    $routeWarn = 0
    $branchWarn = 0
    $otherWarn = 0
    $routeFirstAt = ''
    $routeLastAt = ''
    $violations = @{}
    $violationTotal = 0
    $deadlockLine = ''
    $deadlockOk = $false
    $finalLine = ''
    $finalResources = ''
    $presses = 0
    $smelters = 0

    if (-not ($LogPath -and (Test-Path $LogPath))) {
        return [pscustomobject]@{
            TotalWarnings = 0
            RouteWarnings = 0
            BranchWarnings = 0
            OtherWarnings = 0
            RouteWarnFirstAt = ''
            RouteWarnLastAt = ''
            ViolationCounts = $violations
            ViolationTotal = 0
            DeadlockOk = $false
            DeadlockLine = ''
            FinalLine = ''
            FinalResources = ''
            Presses = 0
            Smelters = 0
        }
    }

    $raw = [string](Get-Content -Raw -Path $LogPath -ErrorAction SilentlyContinue)
    # 官方服务端日志把 ANSI 色码插在字段值中间（[W] 本身也被包着），整段先剥掉再分类。
    # 注意：PowerShell 5.1 不支持 `e 转义（会当字面 e），这里用 [char]27 兼容。
    $esc = [string][char]27
    $clean = [regex]::Replace($raw, "$esc\[[0-9;]*[A-Za-z]", '')
    foreach ($line in ($clean -split "`r?`n")) {
        if ($line -match '^(?:\[([^\]]+)\]\s+)?\[W\]\s+\[mindustry-ai\]') {
            $warnTotal++
            if ($line -match '分线失败') {
                $branchWarn++
            } elseif ($line -match '布线失败') {
                $routeWarn++
                if ($line -match '^\[([^\]]+)\]') {
                    if ($routeFirstAt -eq '') { $routeFirstAt = $Matches[1] }
                    $routeLastAt = $Matches[1]
                }
            } else {
                $otherWarn++
            }
        }
        if ($line -match 'DEADLOCK-VIOLATION\s+([A-Z_]+)') {
            $rule = $Matches[1]
            if (-not $violations.ContainsKey($rule)) { $violations[$rule] = 0 }
            $violations[$rule]++
            $violationTotal++
        }
        if ($line -match 'deadlock ok=(true|false)') {
            $deadlockLine = $line.Trim()
            $deadlockOk = ($Matches[1] -eq 'true')
        }
        if ($line -match 'final t=\d+s tick=\d+ core (.*) rate') {
            $finalLine = $line.Trim()
            $finalResources = $Matches[1].Trim()
        }
        # 关键建筑快照（structs 行）：压机/熔炉台数是"加工链有没有真的建起来"的证据。
        # 只在非 "-" 行上数，`structs -` 表示该采样点没有任何关键建筑。
        if ($line -match '\]\s+structs\s+(.+)') {
            $structText = $Matches[1]
            $presses = ([regex]::Matches($structText, 'graphite-press@')).Count
            $smelters = ([regex]::Matches($structText, 'silicon-smelter@')).Count
        }
    }

    return [pscustomobject]@{
        TotalWarnings   = $warnTotal
        RouteWarnings   = $routeWarn
        BranchWarnings  = $branchWarn
        OtherWarnings   = $otherWarn
        RouteWarnFirstAt = $routeFirstAt
        RouteWarnLastAt = $routeLastAt
        ViolationCounts = $violations
        ViolationTotal  = $violationTotal
        DeadlockOk      = $deadlockOk
        DeadlockLine    = $deadlockLine
        FinalLine       = $finalLine
        FinalResources  = $finalResources
        Presses         = $presses
        Smelters        = $smelters
    }
}

function Wait-EconRun {
    param(
        [Parameter(Mandatory = $true)]$Run,
        [int]$PollSeconds = 2
    )
    # 超时从实例启动时刻起算（即使调用方晚到，也会立即超时而不是再等一整个 TimeoutSeconds）。
    $deadline = $Run.StartedAt.AddSeconds($Run.TimeoutSeconds)
    $timedOut = $false
    while ($true) {
        $p = $Run.Process
        if ($p.HasExited) { break }
        if ((Get-Date) -ge $deadline) {
            $timedOut = $true
            try { $p.Kill($true) } catch { try { $p.Kill() } catch { } }
            break
        }
        Start-Sleep -Seconds $PollSeconds
    }
    $Run.Process.WaitForExit(5000) | Out-Null

    $parsed = Get-EconRunResult -LogPath $Run.Log
    $done = $parsed.Done
    $ticksDone = $parsed.Ticks
    $gameSeconds = $parsed.GameSeconds
    $wallSeconds = $parsed.WallSeconds
    $tps = $parsed.Tps
    $violations = $parsed.Violations

    # 如指定 LogDir：复制 server.log 与 err.log 归档（保留现场）。
    $savedLog = $null
    if ($Run.LogDir) {
        New-Item -ItemType Directory -Force -Path $Run.LogDir | Out-Null
        $name = "{0}-s{1}-p{2}.log" -f (($Run.Map -replace '[^A-Za-z0-9._-]', '_')), $Run.Seed, $Run.Port
        $savedLog = Join-Path $Run.LogDir $name
        if (Test-Path $Run.Log) { Copy-Item $Run.Log $savedLog -Force }
        if (Test-Path $Run.ErrLog) { Copy-Item $Run.ErrLog ($savedLog + '.err') -Force }
    }

    $exitCode = $Run.Process.ExitCode
    $ok = $done -and ($violations.Count -eq 0) -and -not $timedOut -and ($exitCode -eq 0)
    $result = [pscustomobject]@{
        Map = $Run.Map
        Team = $Run.Team
        Seed = $Run.Seed
        Port = $Run.Port
        Dir = $Run.Dir
        Log = $Run.Log
        SavedLog = $savedLog
        Done = $done
        Ticks = $ticksDone
        GameSeconds = $gameSeconds
        WallSeconds = $wallSeconds
        Tps = $tps
        ExitCode = $exitCode
        TimedOut = $timedOut
        Violations = ($violations -join ',')
        # 仅供内部使用：解析后的违规列表
        ViolationList = $violations
        Ok = $ok
        HasEndMarker = $done
    }

    # 默认保留现场日志目录（便于查失败/对照）；-Clean 且已用 -LogDir 归档日志时，成功后才清理临时目录。
    if ($Run.Clean -and $ok -and $savedLog -and (Test-Path $Run.Dir)) {
        Remove-Item $Run.Dir -Recurse -Force -ErrorAction SilentlyContinue
    }
    return $result
}

function Invoke-EconRun {
    param(
        [Parameter(Mandatory = $true)]$Run
    )
    return (Wait-EconRun -Run $Run)
}

Export-ModuleMember -Function Get-FreeTcpPort, Resolve-HarnessModJar, New-HarnessRunDir, Start-EconRunAsync, Wait-EconRun, Invoke-EconRun, Get-EconRunResult, Get-EconLogSummary
