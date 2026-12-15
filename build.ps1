$ErrorActionPreference = "Stop"

$Root = $PSScriptRoot
$SdkRoot = "G:\android-dev\sdk"
$PlatformJar = "$SdkRoot\platforms\android-34\android.jar"
$BuildTools = "$SdkRoot\build-tools\34.0.0"
$Aapt2 = "$BuildTools\aapt2.exe"
$D8 = "$BuildTools\d8.bat"
$R8Jar = "G:\android-dev\r8.jar"
$ZipAlign = "$BuildTools\zipalign.exe"
$ApkSigner = "$BuildTools\apksigner.bat"

$BuildDir = "G:\android-dev\build-blockpanel"
$Keystore = "G:\android-dev\blockpanel-debug.keystore"
$DistDir = "$Root\dist"
$ManifestText = Get-Content "$Root\app\src\main\AndroidManifest.xml" -Raw
$AppVersion = if ($ManifestText -match 'android:versionName="([^"]+)"') { $Matches[1] } else { "1.0.0" }
$OutApk = "$DistDir\BlockPanel-v$AppVersion.apk"

foreach ($p in @($PlatformJar, $Aapt2, $D8, $ZipAlign, $ApkSigner)) {
    if (-not (Test-Path $p)) { throw "Missing required Android SDK tool: $p" }
}

Write-Host "[1/6] Cleaning build directory ($BuildDir)..."
if (Test-Path $BuildDir) { Remove-Item -Recurse -Force $BuildDir }
New-Item -ItemType Directory -Force "$BuildDir\res_flat", "$BuildDir\gen", "$BuildDir\classes", "$BuildDir\dex", $DistDir | Out-Null

Write-Host "[2/6] Compiling Android resources with aapt2..."
& $Aapt2 compile --dir "$Root\app\src\main\res" -o "$BuildDir\res_flat\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& $Aapt2 link `
    -I $PlatformJar `
    --manifest "$Root\app\src\main\AndroidManifest.xml" `
    -R "$BuildDir\res_flat\res.zip" `
    --java "$BuildDir\gen" `
    --auto-add-overlay `
    -o "$BuildDir\unaligned.apk"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] Compiling Java sources (JDK --release 11)..."
$JavaFiles = @(
    Get-ChildItem "$Root\app\src\main\java" -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
    Get-ChildItem "$BuildDir\gen" -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
)
& javac --release 11 -encoding UTF-8 -cp $PlatformJar -d "$BuildDir\classes" @JavaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] Converting bytecode to DEX with D8..."
$ClassFiles = Get-ChildItem "$BuildDir\classes" -Recurse -Filter "*.class" | Select-Object -ExpandProperty FullName
if (Test-Path $R8Jar) {
    & java -cp $R8Jar com.android.tools.r8.D8 --min-api 21 --lib $PlatformJar --output "$BuildDir\dex" @ClassFiles
} else {
    & $D8 --min-api 21 --lib $PlatformJar --output "$BuildDir\dex" @ClassFiles
}
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] Packaging classes.dex & assets (POSIX '/') & zipaligning APK..."
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$BuildDir\unaligned.apk", "Update")
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$BuildDir\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    $AssetsRoot = (Resolve-Path "$Root\app\src\main\assets").Path
    Get-ChildItem $AssetsRoot -Recurse -File | ForEach-Object {
        $rel = $_.FullName.Substring($AssetsRoot.Length).TrimStart('\', '/').Replace('\', '/')
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $_.FullName, "assets/$rel", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally {
    $zip.Dispose()
}

& $ZipAlign -f -p 4 "$BuildDir\unaligned.apk" "$BuildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] Signing APK with apksigner..."
if (-not (Test-Path $Keystore)) {
    $Keytool = (Get-Command keytool -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source -First 1)
    if (-not $Keytool) {
        $jhLine = (cmd /c "java -XshowSettings:properties -version 2>&1" | Select-String "java.home = " | Select-Object -First 1)
        if ($jhLine) {
            $cand = Join-Path ($jhLine.ToString().Split('=')[1].Trim()) "bin\keytool.exe"
            if (Test-Path $cand) { $Keytool = $cand }
        }
    }
    if (-not $Keytool) { throw "Cannot find keytool.exe" }
    & $Keytool -genkeypair -keystore $Keystore -storepass blockpanel -keypass blockpanel -alias blockpanel -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=BlockPanel, O=BlockPanel, C=CN"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

& $ApkSigner sign --ks $Keystore --ks-pass pass:blockpanel --key-pass pass:blockpanel --ks-key-alias blockpanel --out $OutApk "$BuildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& $ApkSigner verify --print-certs $OutApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

# 按版本号归档源码与 APK，保留每个版本的完整快照
$ReleaseDir = "$Root\releases\v$AppVersion"
if (Test-Path $ReleaseDir) { Remove-Item -Recurse -Force $ReleaseDir }
New-Item -ItemType Directory -Force $ReleaseDir | Out-Null
foreach ($item in @("app", "scripts", "test", "build.ps1", "LICENSE", "README.md")) {
    $srcItem = Join-Path $Root $item
    if (Test-Path $srcItem) {
        Copy-Item -Recurse -Force $srcItem (Join-Path $ReleaseDir $item)
    }
}
Copy-Item -Force $OutApk (Join-Path $ReleaseDir "BlockPanel-v$AppVersion.apk")

$sizeKb = [math]::Round((Get-Item $OutApk).Length / 1KB, 1)
Write-Host ""
Write-Host "BUILD SUCCESS: $OutApk ($sizeKb KB)" -ForegroundColor Green
Write-Host "ARCHIVED SNAPSHOT: $ReleaseDir" -ForegroundColor Cyan
