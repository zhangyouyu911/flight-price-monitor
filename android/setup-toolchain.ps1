# 下载并解压安卓打包/安装工具链（JDK 17 + build-tools 34 + Android 14 平台 + platform-tools）
# 只需执行一次；工具链放在项目外的 .android-build 目录，不进入代码仓库。
# 用法:
#   powershell -ExecutionPolicy Bypass -File android\setup-toolchain.ps1
#   powershell -ExecutionPolicy Bypass -File android\setup-toolchain.ps1 -PlatformToolsOnly
param(
    [switch]$PlatformToolsOnly
)

$ErrorActionPreference = "Stop"

$projectDir = Split-Path $PSScriptRoot -Parent
$work = Join-Path (Split-Path $projectDir -Parent) ".android-build"
$dl = Join-Path $work "downloads"
$tc = Join-Path $work "toolchain"
New-Item -ItemType Directory -Force $dl, $tc | Out-Null

$items = @(
    @{
        Name   = "platform-tools.zip"
        Url    = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
        Target = Join-Path $tc "platform-tools"
        Marker = Join-Path $tc "platform-tools\adb.exe"
    }
)

if (-not $PlatformToolsOnly) {
    $items = @(
        @{
            Name   = "jdk17.zip"
            Url    = "https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/x64/windows/OpenJDK17U-jdk_x64_windows_hotspot_17.0.21_9.zip"
            Target = Join-Path $tc "jdk"
            Marker = Join-Path $tc "jdk\bin\javac.exe"
        },
        @{
            Name   = "build-tools.zip"
            Url    = "https://dl.google.com/android/repository/build-tools_r34-windows.zip"
            Target = Join-Path $tc "build-tools\34.0.0"
            Marker = Join-Path $tc "build-tools\34.0.0\aapt2.exe"
        },
        @{
            Name   = "platform34.zip"
            Url    = "https://dl.google.com/android/repository/platform-34-ext7_r03.zip"
            Target = Join-Path $tc "platforms\android-34"
            Marker = Join-Path $tc "platforms\android-34\android.jar"
        }
    ) + $items
}

function Expand-ToolZip($zip, $target, $marker) {
    if ((Test-Path $marker) -and (Get-Item $marker).Length -gt 0) {
        Write-Host "已就绪，跳过解压: $target"
        return
    }
    $tmp = "$target._tmp"
    if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
    if (Test-Path $target) { Remove-Item $target -Recurse -Force }
    Expand-Archive -Path $zip -DestinationPath $tmp -Force
    $inner = Get-ChildItem $tmp -Directory | Select-Object -First 1
    if (-not $inner) { throw "压缩包结构异常: $zip" }
    New-Item -ItemType Directory -Force (Split-Path $target -Parent) | Out-Null
    Move-Item $inner.FullName $target
    Remove-Item $tmp -Recurse -Force
    if (-not (Test-Path $marker)) {
        throw "解压后缺少: $marker"
    }
}

foreach ($item in $items) {
    $file = Join-Path $dl $item.Name
    $needDl = -not ((Test-Path $file) -and (Get-Item $file).Length -gt 1MB)
    # platform-tools 用 latest，若本地 adb 已存在则不强制重下
    if ($item.Name -eq "platform-tools.zip" -and (Test-Path $item.Marker)) {
        Write-Host "已存在，跳过下载: $($item.Name)"
        continue
    }
    if ($needDl) {
        Write-Host "下载 $($item.Name) ..."
        & curl.exe -L --retry 3 --retry-delay 2 -o $file $item.Url
        if ($LASTEXITCODE -ne 0) { throw "下载失败: $($item.Url)" }
        if (-not ((Test-Path $file) -and (Get-Item $file).Length -gt 1MB)) {
            throw "下载文件异常或过小: $file"
        }
    } else {
        Write-Host "已存在，跳过下载: $($item.Name)"
    }
    Expand-ToolZip $file $item.Target $item.Marker
}

Write-Host "工具链就绪: $tc" -ForegroundColor Green
if (Test-Path (Join-Path $tc "platform-tools\adb.exe")) {
    Write-Host "adb: $(Join-Path $tc 'platform-tools\adb.exe')"
}
