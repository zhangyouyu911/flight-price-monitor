# 无 Gradle 的 Android APK 构建脚本（aapt2 + javac + d8 + zipalign + apksigner）
# 用法:
#   powershell -ExecutionPolicy Bypass -File android\build.ps1
#   powershell -ExecutionPolicy Bypass -File android\build.ps1 -Install -Launch
#   powershell -ExecutionPolicy Bypass -File android\build.ps1 -Release          # 上架正式签名
#   powershell -ExecutionPolicy Bypass -File android\build.ps1 -Release -Install
param(
    [switch]$Install,
    [switch]$Launch,
    [switch]$Release
)
$ErrorActionPreference = "Stop"

$androidDir = $PSScriptRoot
$projectDir = Split-Path $androidDir -Parent
$work = Join-Path (Split-Path $projectDir -Parent) ".android-build"
$jdkHome = Join-Path $work "toolchain\jdk"
$btHome = Join-Path $work "toolchain\build-tools\34.0.0"
$androidJar = Join-Path $work "toolchain\platforms\android-34\android.jar"

# aapt2 不支持包含中文的路径：自动映射到临时盘符后重新执行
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
        $mappedScript = Join-Path "${drive}:\" (Join-Path $rel "android\build.ps1")
        $childArgs = @()
        foreach ($k in $PSBoundParameters.Keys) {
            $v = $PSBoundParameters[$k]
            if ($v -is [System.Management.Automation.SwitchParameter]) {
                if ($v.IsPresent) { $childArgs += "-$k" }
            } elseif ($null -ne $v -and "$v" -ne "") {
                $childArgs += @("-$k", "$v")
            }
        }
        Write-Host "检测到中文路径，已临时映射 ${drive}: 并重新构建 ..." -ForegroundColor Yellow
        & powershell -ExecutionPolicy Bypass -File $mappedScript @childArgs
        $code = $LASTEXITCODE
    } finally {
        subst "${drive}:" /d
    }
    exit $code
}

$javac = Join-Path $jdkHome "bin\javac.exe"
$jar = Join-Path $jdkHome "bin\jar.exe"
$keytool = Join-Path $jdkHome "bin\keytool.exe"
$aapt2 = Join-Path $btHome "aapt2.exe"
$zipalign = Join-Path $btHome "zipalign.exe"
$d8 = Join-Path $btHome "d8.bat"
$apksigner = Join-Path $btHome "apksigner.bat"

foreach ($tool in @($javac, $aapt2, $zipalign, $d8, $apksigner, $androidJar)) {
    if (-not (Test-Path $tool)) {
        throw "缺少构建工具: $tool`n请先运行同目录下的 setup-toolchain.ps1"
    }
}

$env:JAVA_HOME = $jdkHome
$env:PATH = "$jdkHome\bin;$env:PATH"

$build = Join-Path $androidDir "build"
$genDir = Join-Path $build "gen"
$classesDir = Join-Path $build "classes"
$dexDir = Join-Path $build "dex"
$outDir = Join-Path $projectDir "dist"

if (Test-Path $build) { Remove-Item $build -Recurse -Force }
New-Item -ItemType Directory -Force $genDir, $classesDir, $dexDir, $outDir | Out-Null

Write-Host "[1/6] 编译资源 ..."
$resZip = Join-Path $build "res.zip"
& $aapt2 compile --dir (Join-Path $androidDir "res") -o $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

Write-Host "[2/6] 链接资源与清单 ..."
$unsigned = Join-Path $build "app-unsigned.apk"
$manifestSrc = Join-Path $androidDir "AndroidManifest.xml"
$manifestUse = $manifestSrc
# 日常调试包打开 debuggable，便于安装脚本 run-as 备份数据；正式包保持关闭
if (-not $Release) {
    $manifestText = Get-Content -Raw -Encoding UTF8 $manifestSrc
    if ($manifestText -notmatch 'android:debuggable=') {
        $manifestText = $manifestText -replace '<application\s+', '<application android:debuggable="true" '
        $manifestUse = Join-Path $build "AndroidManifest.debug.xml"
        Set-Content -Path $manifestUse -Value $manifestText -Encoding UTF8
    }
}
& $aapt2 link -o $unsigned -I $androidJar `
    --manifest $manifestUse `
    -R $resZip --java $genDir `
    --min-sdk-version 26 --target-sdk-version 34 --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Write-Host "[3/6] 编译 Java 源码 ..."
$sources = @()
$sources += (Get-ChildItem $genDir -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$sources += (Get-ChildItem (Join-Path $androidDir "java") -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& $javac -encoding UTF-8 -source 8 -target 8 -nowarn -classpath $androidJar -d $classesDir @sources
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "[4/6] 生成 dex ..."
$classesJar = Join-Path $build "classes.jar"
& $jar cf $classesJar -C $classesDir .
& $d8 --release --min-api 26 --lib $androidJar --output $dexDir $classesJar
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

# 把 classes.dex 写入 APK 根目录
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($unsigned, "Update")
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, (Join-Path $dexDir "classes.dex"), "classes.dex",
        [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
} finally {
    $zip.Dispose()
}

Write-Host "[5/6] 对齐 ..."
$aligned = Join-Path $build "app-aligned.apk"
& $zipalign -f -p 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

function Read-SigningProperties([string]$path) {
    $map = @{}
    Get-Content -Encoding UTF8 $path | ForEach-Object {
        $line = $_.Trim()
        if ($line -eq "" -or $line.StartsWith("#")) { return }
        $i = $line.IndexOf("=")
        if ($i -lt 1) { return }
        $k = $line.Substring(0, $i).Trim()
        $v = $line.Substring($i + 1).Trim()
        $map[$k] = $v
    }
    return $map
}

Write-Host "[6/6] 签名 ..."
$signMode = "debug"
$keystore = ""
$ksAlias = "flightpricemonitor"
$ksPass = "android"
$keyPass = "android"

if ($Release) {
    $propsFile = Join-Path $androidDir "signing.properties"
    if (-not (Test-Path $propsFile)) {
        throw "未找到正式签名配置: $propsFile`n请先运行: powershell -File android\create-release-keystore.ps1"
    }
    $props = Read-SigningProperties $propsFile
    foreach ($need in @("storeFile", "storePassword", "keyAlias", "keyPassword")) {
        if (-not $props.ContainsKey($need) -or [string]::IsNullOrWhiteSpace($props[$need])) {
            throw "signing.properties 缺少字段: $need"
        }
    }
    $keystore = $props["storeFile"]
    if (-not [System.IO.Path]::IsPathRooted($keystore)) {
        $keystore = Join-Path $androidDir ($keystore -replace "/", "\")
    }
    if (-not (Test-Path $keystore)) {
        throw "正式证书不存在: $keystore`n请先运行 create-release-keystore.ps1"
    }
    $ksAlias = $props["keyAlias"]
    $ksPass = $props["storePassword"]
    $keyPass = $props["keyPassword"]
    $signMode = "release"
    Write-Host "使用正式签名: $keystore"
} else {
    $keystore = Join-Path $work "keystore\flightpricemonitor.jks"
    if (-not (Test-Path $keystore)) {
        New-Item -ItemType Directory -Force (Split-Path $keystore -Parent) | Out-Null
        & $keytool -genkeypair -keystore $keystore -storepass android -keypass android `
            -alias flightpricemonitor -keyalg RSA -keysize 2048 -validity 10000 `
            -dname "CN=Flight Price Monitor, OU=Dev, O=Flight Price Monitor, L=Shenzhen, S=Guangdong, C=CN"
        if ($LASTEXITCODE -ne 0) { throw "生成调试签名证书失败" }
    }
    Write-Host "使用调试签名（日常安装）。上架请加 -Release"
}

$manifestPath = Join-Path $androidDir "AndroidManifest.xml"
$manifestText = Get-Content -Raw -Encoding UTF8 $manifestPath
$versionName = "0.0.0"
$versionCode = "0"
if ($manifestText -match 'android:versionName="([^"]+)"') { $versionName = $Matches[1] }
if ($manifestText -match 'android:versionCode="([^"]+)"') { $versionCode = $Matches[1] }

$apkName = if ($Release) { "flight-price-monitor-$versionName-release.apk" } else { "flight-price-monitor-$versionName.apk" }
$apk = Join-Path $outDir $apkName
# 只保留当前版本这一个 APK
Get-ChildItem $outDir -Filter "flight-price-monitor*.apk" -ErrorAction SilentlyContinue | Remove-Item -Force
& $apksigner sign --ks $keystore --ks-key-alias $ksAlias `
    --ks-pass "pass:$ksPass" --key-pass "pass:$keyPass" --out $apk $aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner 签名失败" }

& $apksigner verify --print-certs $apk
if ($LASTEXITCODE -ne 0) { throw "APK 签名校验失败" }

$size = [math]::Round((Get-Item $apk).Length / 1KB, 1)
Write-Host ""
Write-Host "===== 构建完成 =====" -ForegroundColor Green
Write-Host "版本: $versionName (versionCode $versionCode)"
Write-Host "签名: $signMode"
Write-Host "APK: $apk ($size KB)"
if ($Release) {
    Write-Host "此包可用于应用市场上架提交（请同时准备隐私政策链接与商店文案，见 docs/）"
}

if ($Install -or $Launch) {
    $installScript = Join-Path $androidDir "install.ps1"
    Write-Host ""
    Write-Host "继续安装到手机 ..."
    if ($Launch) {
        & powershell -ExecutionPolicy Bypass -File $installScript -Launch
    } else {
        & powershell -ExecutionPolicy Bypass -File $installScript
    }
    if ($LASTEXITCODE -ne 0) { throw "安装失败" }
}
