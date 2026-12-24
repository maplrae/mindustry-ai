param(
    [Parameter(Mandatory=$true)][string]$SpecCsv,
    [int]$Seconds = 600,
    [long]$Seed = 42,
    [int]$StartPort = 16601
)

$specs = $SpecCsv -split ";"
$root = "D:\xiaorui\mindustry-ai"
$jar = Join-Path $root "dist\mindustry-ai-0.6.12-desktop.jar"
$serverJar = "D:\Downloads\server-release.jar"
$logRoot = Join-Path $root ".scratch\mvp-1.0\research\logs"
New-Item -ItemType Directory -Force $logRoot | Out-Null

$procIds = @()
$port = $StartPort
foreach ($s in $specs) {
    if ([string]::IsNullOrWhiteSpace($s)) { continue }
    $parts = $s -split "@", 2
    $mapName = $parts[0].Trim()
    $mapFile = Join-Path $root $parts[1].Trim()
    $slug = ($mapName -replace '[^A-Za-z0-9]', '').ToLower()

    $dir = Join-Path $env:TEMP "mvp10-srv-$slug-$port"
    if (Test-Path $dir) { Remove-Item $dir -Recurse -Force -ErrorAction SilentlyContinue }
    New-Item -ItemType Directory -Force "$dir\config\mods", "$dir\config\maps" | Out-Null
    Copy-Item $jar "$dir\config\mods\" -Force
    Copy-Item $mapFile "$dir\config\maps\" -Force

    $logOut = Join-Path $logRoot "srv-$slug-s$Seed.log"
    if (Test-Path $logOut) { Remove-Item $logOut -Force }

    $batPath = Join-Path $dir "run.bat"
    $batLines = @(
        "@echo off",
        "cd /d `"$dir`"",
        "java -Xmx768m -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dmindustryai.serverTest=true -Dmindustryai.test.team=sharded -Dmindustryai.test.seconds=$Seconds -Dmindustryai.test.buildSpeed=8 -Dmindustryai.test.seed=$Seed -jar `"$serverJar`" `"config port $port,host $mapName survival`" > `"$logOut`" 2>&1"
    )
    [System.IO.File]::WriteAllLines($batPath, $batLines, [System.Text.Encoding]::Default)

    $p = Start-Process -FilePath $batPath -WorkingDirectory $dir -PassThru
    Write-Host "started $mapName on port $port pid=$($p.Id) log=$logOut"
    $procIds += $p.Id
    $port++
}

# 按端口轮询日志中的 done realSeconds 或进程退出，避免包装进程退出导致误判
$deadline = (Get-Date).AddSeconds($Seconds + 180)
while ((Get-Date) -lt $deadline) {
    $allDone = $true
    foreach ($childId in $procIds) {
        $procObj = Get-Process -Id $childId -ErrorAction SilentlyContinue
        if ($procObj -and -not $procObj.HasExited) { $allDone = $false }
    }
    # 同时检查是否还有 java 在跑这些端口
    if ($allDone) {
        $anyJava = Get-Process java -ErrorAction SilentlyContinue
        if (-not $anyJava) { break }
    }
    Start-Sleep -Seconds 10
}

foreach ($s in $specs) {
    $logOut = Join-Path $logRoot ("srv-" + (($s.Split('@')[0] -replace '[^A-Za-z0-9]','').ToLower()) + "-s$Seed.log")
    $done = Select-String -Path $logOut -Pattern "done realSeconds" -ErrorAction SilentlyContinue
    Write-Host "$logOut done=$($null -ne $done)"
}
