# 生成上架用正式签名证书（只生成一次，务必备份）
# 用法:
#   powershell -ExecutionPolicy Bypass -File android\create-release-keystore.ps1
# 可选参数:
#   -StorePassword xxx -KeyPassword xxx -DName "CN=...,O=...,C=CN"
param(
    [string]$StorePassword = "",
    [string]$KeyPassword = "",
    [string]$DName = "CN=Flight Price Monitor, OU=Mobile, O=Flight Price Monitor, L=Shenzhen, ST=Guangdong, C=CN",
    [string]$Alias = "flightpricemonitor"
)

$ErrorActionPreference = "Stop"
$androidDir = $PSScriptRoot
$projectDir = Split-Path $androidDir -Parent
$work = Join-Path (Split-Path $projectDir -Parent) ".android-build"
$jdkHome = Join-Path $work "toolchain\jdk"
$keytool = Join-Path $jdkHome "bin\keytool.exe"
if (-not (Test-Path $keytool)) {
    throw "找不到 keytool，请先运行 android\setup-toolchain.ps1"
}

$ksDir = Join-Path $work "keystore"
New-Item -ItemType Directory -Force $ksDir | Out-Null
$ksPath = Join-Path $ksDir "flightpricemonitor-release.jks"
if (Test-Path $ksPath) {
    throw "正式证书已存在: $ksPath`n如需重建请先备份并手动删除（重建后无法覆盖安装旧包）。"
}

function New-RandomSecret([int]$len = 20) {
    $chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%"
    $rnd = New-Object byte[] $len
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($rnd)
    return -join ($rnd | ForEach-Object { $chars[$_ % $chars.Length] })
}

if ([string]::IsNullOrWhiteSpace($StorePassword)) { $StorePassword = New-RandomSecret 24 }
if ([string]::IsNullOrWhiteSpace($KeyPassword)) { $KeyPassword = $StorePassword }

Write-Host "正在生成正式签名证书 ..."
& $keytool -genkeypair -keystore $ksPath -storepass $StorePassword -keypass $KeyPassword `
    -alias $Alias -keyalg RSA -keysize 2048 -validity 10000 -dname $DName
if ($LASTEXITCODE -ne 0) { throw "生成正式证书失败" }

$propsPath = Join-Path $androidDir "signing.properties"
@"
# 由 create-release-keystore.ps1 自动生成 — 勿提交到 Git
storeFile=$($ksPath -replace '\\','/')
storePassword=$StorePassword
keyAlias=$Alias
keyPassword=$KeyPassword
"@ | Set-Content -Encoding UTF8 $propsPath

$backupTxt = Join-Path $ksDir "RELEASE-KEY-BACKUP.txt"
@"
Flight Price Monitor 正式签名备份（请存到密码管理器 / 离线盘，勿发给他人）
生成时间: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
keystore: $ksPath
alias: $Alias
storePassword: $StorePassword
keyPassword: $KeyPassword
dname: $DName

丢失此证书将无法对已上架应用做覆盖更新！
"@ | Set-Content -Encoding UTF8 $backupTxt

Write-Host ""
Write-Host "===== 正式证书已生成 =====" -ForegroundColor Green
Write-Host "证书: $ksPath"
Write-Host "配置: $propsPath"
Write-Host "备份: $backupTxt"
Write-Host ""
Write-Host "上架打包: powershell -ExecutionPolicy Bypass -File android\build.ps1 -Release"
Write-Host "请立即备份 keystore 与 RELEASE-KEY-BACKUP.txt，不要提交到 Git。"
