# Install dist/flight-price-monitor-*.apk
# - Prefer replace install (-r -d) to keep data
# - Detect legacy package com.jipiao.monitor, backup then uninstall (avoid dual icons)
# - On signature conflict: backup -> uninstall -> install -> restore
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File android\install.ps1
#   powershell -ExecutionPolicy Bypass -File android\install.ps1 -Build -Launch
param(
    [switch]$Build,
    [switch]$Launch,
    [switch]$NoGrant,
    [string]$Serial
)

$ErrorActionPreference = "Stop"

$androidDir = $PSScriptRoot
$projectDir = Split-Path $androidDir -Parent
$work = Join-Path (Split-Path $projectDir -Parent) ".android-build"
$adbLocal = Join-Path $work "toolchain\platform-tools\adb.exe"
$distDir = Join-Path $projectDir "dist"
$backupRoot = Join-Path $work "app-data-backup"
$package = "com.flightpricemonitor.app"
$legacyPackages = @("com.travelmonitor.app", "com.jipiao.monitor")
$activity = ".MainActivity"

# 中文路径下 adb 传递 UTF-8 路径不可靠：自动映射到临时盘符后重新执行
if ($work -match '[^\x00-\x7F]') {
    $root = Split-Path $projectDir -Parent
    $drive = $null
    foreach ($c in @('Z','Y','X','W','V','U','T','S','R','Q','P','O','N','M','L','K','J','I','H','G','F','E','D')) {
        if (-not (Test-Path "${c}:\")) { $drive = $c; break }
    }
    if (-not $drive) {
        throw "项目路径包含中文且没有可用盘符。请把项目移动到纯英文路径后重试。"
    }
    subst "${drive}:" $root
    try {
        $rel = $projectDir.Substring($root.Length).TrimStart('\')
        $mappedScript = Join-Path "${drive}:\" (Join-Path $rel "android\install.ps1")
        $childArgs = @()
        foreach ($k in $PSBoundParameters.Keys) {
            $v = $PSBoundParameters[$k]
            if ($v -is [System.Management.Automation.SwitchParameter]) {
                if ($v.IsPresent) { $childArgs += "-$k" }
            } elseif ($null -ne $v -and "$v" -ne "") {
                $childArgs += @("-$k", "$v")
            }
        }
        Write-Host "检测到中文路径，已临时映射 ${drive}: 并重新安装 ..." -ForegroundColor Yellow
        & powershell -ExecutionPolicy Bypass -File $mappedScript @childArgs
        $code = $LASTEXITCODE
    } finally {
        subst "${drive}:" /d
    }
    exit $code
}

function Resolve-Apk {
    $found = Get-ChildItem $distDir -Filter "flight-price-monitor-*.apk" -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if ($found) { return $found.FullName }
    $legacy = Join-Path $distDir "flight-price-monitor.apk"
    if (Test-Path $legacy) { return $legacy }
    return $null
}

function Find-Adb {
    if (Test-Path $adbLocal) { return $adbLocal }
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

function Ensure-PlatformTools {
    if (Test-Path $adbLocal) { return }
    Write-Host "Local adb missing, downloading platform-tools ..." -ForegroundColor Yellow
    $setup = Join-Path $androidDir "setup-toolchain.ps1"
    if (-not (Test-Path $setup)) {
        throw "Missing setup-toolchain.ps1"
    }
    & powershell -ExecutionPolicy Bypass -File $setup -PlatformToolsOnly
    if (-not (Test-Path $adbLocal)) {
        throw "platform-tools install failed: $adbLocal"
    }
}

function Get-DeviceRows([string]$AdbPath) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $raw = & $AdbPath devices -l 2>&1 | Out-String
    } finally {
        $ErrorActionPreference = $prev
    }
    $rows = @()
    foreach ($line in ($raw -split "`r?`n")) {
        if ($line -match '^\s*$' -or $line -match 'List of devices') { continue }
        if ($line -match '^(\S+)\s+(\S+)(.*)$') {
            $rows += [PSCustomObject]@{
                Serial = $Matches[1]
                State  = $Matches[2]
                Extra  = $Matches[3].Trim()
            }
        }
    }
    return $rows
}

function Wait-ForDevice([string]$AdbPath, [string]$WantSerial, [int]$TimeoutSec = 45) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $lastStates = ""
    while ((Get-Date) -lt $deadline) {
        $rows = @(Get-DeviceRows $AdbPath)
        if ($WantSerial) {
            $rows = @($rows | Where-Object { $_.Serial -eq $WantSerial })
        }
        $ready = @($rows | Where-Object { $_.State -eq "device" })
        if ($ready.Count -eq 1) { return $ready[0].Serial }
        if ($ready.Count -gt 1) {
            Write-Host "Multiple devices; pass -Serial:" -ForegroundColor Yellow
            $ready | ForEach-Object { Write-Host ("  {0}  {1}" -f $_.Serial, $_.Extra) }
            throw "Multiple devices without -Serial"
        }
        $states = ($rows | ForEach-Object { "{0}:{1}" -f $_.Serial, $_.State }) -join ", "
        if ($states -ne $lastStates) {
            if (-not $states) { Write-Host "Waiting for phone ..." }
            else { Write-Host "Device state: $states" }
            $lastStates = $states
        }
        Start-Sleep -Seconds 2
    }
    throw "No device in 'device' state (enable USB debugging)"
}

function Invoke-Adb([string]$AdbPath, [string]$DevSerial, [string[]]$AdbArgs) {
    $all = @("-s", $DevSerial) + $AdbArgs
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & $AdbPath @all 2>&1 | ForEach-Object { "$_" }
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($null -eq $code) { $code = 0 }
    return [PSCustomObject]@{ Code = [int]$code; Output = ($output -join "`n") }
}

function Test-PackageInstalled([string]$Pkg) {
    $r = Invoke-Adb $script:adb $script:serial @("shell", "pm", "path", $Pkg)
    return ($r.Output -match "package:")
}

function Get-PackageVersion([string]$Pkg) {
    $r = Invoke-Adb $script:adb $script:serial @("shell", "dumpsys", "package", $Pkg)
    $name = "?"
    $code = "?"
    if ($r.Output -match 'versionName=([^\s]+)') { $name = $Matches[1] }
    if ($r.Output -match 'versionCode=(\d+)') { $code = $Matches[1] }
    return [PSCustomObject]@{ Name = $name; Code = $code }
}

function Backup-PackageData([string]$Pkg) {
    if (-not (Test-PackageInstalled $Pkg)) { return $null }
    New-Item -ItemType Directory -Force $backupRoot | Out-Null
    $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
    $dir = Join-Path $backupRoot ("{0}-{1}" -f $Pkg, $stamp)
    New-Item -ItemType Directory -Force $dir | Out-Null
    Write-Host "Backup $Pkg -> $dir" -ForegroundColor Cyan

    $tarRemote = "/data/local/tmp/tm_backup_$stamp.tar"
    $cmd = "run-as $Pkg tar -cf $tarRemote shared_prefs databases files; echo EXIT:`$?"
    $mk = Invoke-Adb $script:adb $script:serial @("shell", "sh", "-c", $cmd)
    $ls = Invoke-Adb $script:adb $script:serial @("shell", "ls", $tarRemote)
    if (($mk.Output -match "EXIT:0") -or ($ls.Output -match "tm_backup")) {
        $localTar = Join-Path $dir "data.tar"
        Invoke-Adb $script:adb $script:serial @("pull", $tarRemote, $localTar) | Out-Null
        Invoke-Adb $script:adb $script:serial @("shell", "rm", "-f", $tarRemote) | Out-Null
        if (Test-Path $localTar) {
            Write-Host "  run-as backup ok" -ForegroundColor Green
            return $dir
        }
    }

    $ext = "/sdcard/Android/data/$Pkg/files/backup"
    $lsExt = Invoke-Adb $script:adb $script:serial @("shell", "ls", $ext)
    if ($lsExt.Output -notmatch "No such|Permission|error|Failed") {
        $localExt = Join-Path $dir "external-backup"
        New-Item -ItemType Directory -Force $localExt | Out-Null
        Invoke-Adb $script:adb $script:serial @("pull", $ext, $localExt) | Out-Null
        Write-Host "  pulled external backup dir" -ForegroundColor Green
        return $dir
    }

    Write-Host "  private data not readable; replace-install keeps same-package data" -ForegroundColor Yellow
    return $dir
}

function Restore-PackageData([string]$Pkg, [string]$BackupDir) {
    if (-not $BackupDir -or -not (Test-Path $BackupDir)) { return }
    $tar = Join-Path $BackupDir "data.tar"
    if (Test-Path $tar) {
        Write-Host "Restore $Pkg private data ..." -ForegroundColor Cyan
        $remote = "/data/local/tmp/tm_restore.tar"
        Invoke-Adb $script:adb $script:serial @("push", $tar, $remote) | Out-Null
        $restoreCmd = "run-as $Pkg sh -c 'cd /data/data/$Pkg && tar -xf $remote'"
        Invoke-Adb $script:adb $script:serial @("shell", "sh", "-c", $restoreCmd) | Out-Null
        Invoke-Adb $script:adb $script:serial @("shell", "rm", "-f", $remote) | Out-Null
    }
    $extCfg = Get-ChildItem $BackupDir -Recurse -Filter "config.json" -ErrorAction SilentlyContinue |
        Select-Object -First 1
    $extDb = Get-ChildItem $BackupDir -Recurse -Filter "prices.db" -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($extCfg -or $extDb) {
        $importRemote = "/sdcard/Android/data/$Pkg/files/import"
        Invoke-Adb $script:adb $script:serial @("shell", "mkdir", "-p", $importRemote) | Out-Null
        if ($extCfg) {
            Invoke-Adb $script:adb $script:serial @("push", $extCfg.FullName, "$importRemote/config.json") | Out-Null
        }
        if ($extDb) {
            Invoke-Adb $script:adb $script:serial @("push", $extDb.FullName, "$importRemote/prices.db") | Out-Null
        }
        Write-Host "  staged into App import dir (auto-import on next launch)" -ForegroundColor Green
    }
}

function Install-ApkOnce([string[]]$InstallFlags) {
    $r = Invoke-Adb $script:adb $script:serial ($InstallFlags + @($script:apk))
    if ($r.Output) { Write-Host $r.Output }
    return $r
}

function Install-WithDataKeep {
    Write-Host "Replace-install (keep same-package data) ..."
    $result = Install-ApkOnce @("install", "-r", "-d", "-g", "--no-streaming")
    if ($result.Code -eq 0 -and ($result.Output -match '(?i)Success')) {
        return $true
    }
    Write-Host "Retry default replace-install ..." -ForegroundColor Yellow
    $result = Install-ApkOnce @("install", "-r", "-d", "-g")
    if ($result.Code -eq 0 -and ($result.Output -match '(?i)Success')) {
        return $true
    }

    $out = $result.Output
    $needReinstall = ($out -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE') -or
        ($out -match 'INSTALL_FAILED_VERSION_DOWNGRADE') -or
        ($out -match 'signatures do not match') -or
        ($out -match 'INSTALL_FAILED')

    if (-not $needReinstall) {
        throw "adb install failed (exit=$($result.Code))`n$out"
    }

    Write-Host "Need uninstall+reinstall (signature/downgrade). Backup first ..." -ForegroundColor Yellow
    $bak = Backup-PackageData $package
    Invoke-Adb $script:adb $script:serial @("uninstall", $package) | Out-Null
    $result = Install-ApkOnce @("install", "-g", "--no-streaming")
    if ($result.Code -ne 0 -or ($result.Output -notmatch '(?i)Success')) {
        $result = Install-ApkOnce @("install", "-g")
    }
    if ($result.Code -ne 0 -or ($result.Output -notmatch '(?i)Success')) {
        throw "reinstall failed (exit=$($result.Code))`n$($result.Output)"
    }
    Restore-PackageData $package $bak
    return $true
}

function Remove-LegacyPackages {
    foreach ($leg in $legacyPackages) {
        if (-not (Test-PackageInstalled $leg)) { continue }
        Write-Host "Legacy package found: $leg (causes dual icons)" -ForegroundColor Yellow
        $bak = Backup-PackageData $leg
        if ($bak) {
            Restore-PackageData $package $bak
        }
        Write-Host "Uninstall legacy $leg ..."
        $u = Invoke-Adb $script:adb $script:serial @("uninstall", $leg)
        if ($u.Output) { Write-Host $u.Output }
        if (Test-PackageInstalled $leg) {
            Write-Host "  Could not auto-uninstall $leg. Open new App -> Me -> cleanup" -ForegroundColor Yellow
        } else {
            Write-Host "  Uninstalled $leg" -ForegroundColor Green
        }
    }
}

# ---- main ----
Ensure-PlatformTools
$script:adb = Find-Adb
if (-not $script:adb) { throw "adb not found" }

Write-Host "adb: $($script:adb)"
$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& $script:adb start-server 2>&1 | Out-Null
$ErrorActionPreference = $prevEap

$script:serial = Wait-ForDevice -AdbPath $script:adb -WantSerial $Serial
$info = (Invoke-Adb $script:adb $script:serial @("shell", "getprop", "ro.product.model")).Output.Trim()
$androidVer = (Invoke-Adb $script:adb $script:serial @("shell", "getprop", "ro.build.version.release")).Output.Trim()
Write-Host ("Device ready: {0}  model={1}  android={2}" -f $script:serial, $info, $androidVer) -ForegroundColor Green

$script:apk = Resolve-Apk
if ($Build -or -not $script:apk) {
    if (-not $script:apk) {
        Write-Host "APK missing, building ..." -ForegroundColor Yellow
    } else {
        Write-Host "Rebuilding due to -Build ..."
    }
    & powershell -ExecutionPolicy Bypass -File (Join-Path $androidDir "build.ps1")
    if ($LASTEXITCODE -ne 0) { throw "build failed" }
    $script:apk = Resolve-Apk
}

if (-not $script:apk -or -not (Test-Path $script:apk)) {
    throw "APK not found under dist/"
}

$sizeKb = [math]::Round((Get-Item $script:apk).Length / 1KB, 1)
Write-Host ("Install {0} ({1} KB) ..." -f $script:apk, $sizeKb)

Write-Host "Scan related packages ..."
if (Test-PackageInstalled $package) {
    $v = Get-PackageVersion $package
    Write-Host ("  current {0}  v{1} (code {2})" -f $package, $v.Name, $v.Code)
} else {
    Write-Host "  $package not installed"
}
foreach ($leg in $legacyPackages) {
    if (Test-PackageInstalled $leg) {
        $v = Get-PackageVersion $leg
        Write-Host ("  legacy {0}  v{1} (code {2})  -> backup then uninstall" -f $leg, $v.Name, $v.Code) -ForegroundColor Yellow
    }
}

Install-WithDataKeep | Out-Null
Write-Host "Install ok" -ForegroundColor Green
Remove-LegacyPackages

$left = @()
if (Test-PackageInstalled $package) { $left += $package }
foreach ($leg in $legacyPackages) {
    if (Test-PackageInstalled $leg) { $left += $leg }
}
Write-Host ("Related packages left: {0}" -f (($left -join ", ")))
if ($left.Count -gt 1) {
    Write-Host "Still multiple packages. Open App -> Me -> cleanup old app" -ForegroundColor Yellow
} else {
    Write-Host "Should have only one app icon" -ForegroundColor Green
}

if (-not $NoGrant) {
    Write-Host "Grant notify / overlay / battery whitelist ..."
    Invoke-Adb $script:adb $script:serial @("shell", "pm", "grant", $package, "android.permission.POST_NOTIFICATIONS") | Out-Null
    Invoke-Adb $script:adb $script:serial @("shell", "appops", "set", $package, "SYSTEM_ALERT_WINDOW", "allow") | Out-Null
    Invoke-Adb $script:adb $script:serial @("shell", "dumpsys", "deviceidle", "whitelist", "+$package") | Out-Null
}

$pathLine = (& $script:adb -s $script:serial shell pm path $package 2>$null | Out-String).Trim()
if (-not $pathLine) { throw "package missing after install: $package" }
Write-Host "Package path: $pathLine"

if ($Launch) {
    Write-Host "Launching app ..."
    Invoke-Adb $script:adb $script:serial @("shell", "am", "force-stop", $package) | Out-Null
    $start = Invoke-Adb $script:adb $script:serial @("shell", "am", "start", "-n", "$package/$activity")
    if ($start.Output) { Write-Host $start.Output }
    if ($start.Code -ne 0) { throw "launch failed" }
    Write-Host "Started $package/$activity" -ForegroundColor Green
}

Write-Host ""
Write-Host "===== done =====" -ForegroundColor Green
Write-Host "Reinstall: powershell -ExecutionPolicy Bypass -File android\install.ps1"
Write-Host "Build+Install: powershell -ExecutionPolicy Bypass -File android\install.ps1 -Build -Launch"
