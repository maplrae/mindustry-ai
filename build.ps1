param(
    [string]$Version = "",
    [switch]$Install
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

function Get-ConfiguredVersion {
    $props = Join-Path $root "gradle.properties"
    if(Test-Path $props){
        $line = Get-Content $props | Where-Object { $_ -match "^\s*modVersion\s*=" } | Select-Object -First 1
        if($line){
            return ($line -split "=", 2)[1].Trim()
        }
    }
    return "0.4.23"
}

if($Version -eq ""){
    $Version = Get-ConfiguredVersion
}

$gradle = Join-Path $root ".tools\gradle-9.2.1\bin\gradle.bat"
if(-not (Test-Path $gradle)){
    $gradle = Join-Path $root "gradlew.bat"
}
if(-not (Test-Path $gradle)){
    throw "找不到 Gradle：.tools\gradle-9.2.1\bin\gradle.bat 或 gradlew.bat"
}

Write-Host "Building mindustry-ai $Version ..." -ForegroundColor Cyan

$gradleArgs = @("jar", "--console=plain", "-PmodVersion=$Version")
& $gradle @gradleArgs
if($LASTEXITCODE -ne 0){
    throw "Gradle 构建失败，退出码 $LASTEXITCODE"
}

$jarName = "mindustry-ai-$Version-desktop.jar"
$jarPath = Join-Path $root "build\libs\$jarName"
if(-not (Test-Path $jarPath)){
    throw "构建产物不存在：$jarPath"
}

Write-Host "OK: $jarPath" -ForegroundColor Green
Write-Host "归档: dist\$jarName" -ForegroundColor Green

if($Install){
    $mods = Join-Path $env:APPDATA "Mindustry\mods"
    if(-not (Test-Path $mods)){
        New-Item -ItemType Directory -Path $mods | Out-Null
    }

    # Mindustry 不能同时启用两个同名 mod，安装前清掉旧版本。
    $oldMods = @(Get-ChildItem $mods -Filter "mindustry-ai-*.jar" -File -ErrorAction SilentlyContinue)
    foreach($old in $oldMods){
        Remove-Item $old.FullName -Force -ErrorAction SilentlyContinue
    }
    $legacy = Join-Path $mods "mindustry-aiDesktop.jar"
    if(Test-Path $legacy){
        Remove-Item $legacy -Force
    }

    Copy-Item $jarPath (Join-Path $mods $jarName) -Force
    Write-Host "已安装到: $mods\$jarName" -ForegroundColor Green
}
