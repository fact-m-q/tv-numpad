$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path

# Locate JDK 17
$jdkCandidates = @()
if ($env:JAVA_HOME) { $jdkCandidates += $env:JAVA_HOME }
$jdkCandidates += "$env:LOCALAPPDATA\Android\jdk-17"
$jdkCandidates += (Get-ChildItem 'C:\Program Files\Eclipse Adoptium' -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue | Select-Object -ExpandProperty FullName)
$jdkCandidates += (Get-ChildItem 'C:\Program Files\Microsoft' -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue | Select-Object -ExpandProperty FullName)
$jdkCandidates += (Get-ChildItem 'C:\Program Files\Java' -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue | Select-Object -ExpandProperty FullName)

$jdk = $null
foreach ($c in $jdkCandidates) {
    if ($c -and (Test-Path "$c\bin\javac.exe")) {
        $jdk = $c
        break
    }
}
if (-not $jdk) { throw "JDK 17 not found! Install EclipseAdoptium.Temurin.17.JDK." }
$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$env:PATH"

$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$bt = "$sdk\build-tools\34.0.0"
$androidJar = "$sdk\platforms\android-34\android.jar"

if (-not (Test-Path "$bt\aapt2.exe")) { throw "Missing $bt\aapt2.exe" }
if (-not (Test-Path $androidJar)) { throw "Missing $androidJar" }

$build = "$projectRoot\build"
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force -Path "$build\gen", "$build\classes", "$build\dex" | Out-Null

Write-Host "[1/6] aapt2 compile..."
& "$bt\aapt2.exe" compile --dir "$projectRoot\res" -o "$build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/6] aapt2 link..."
& "$bt\aapt2.exe" link -o "$build\unaligned.apk" -I $androidJar --manifest "$projectRoot\AndroidManifest.xml" --java "$build\gen" "$build\res.zip" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] javac..."
$javaFiles = @(Get-ChildItem -Recurse -Path "$projectRoot\src", "$build\gen" -Filter '*.java' | Select-Object -ExpandProperty FullName)
& "$jdk\bin\javac.exe" --release 17 -encoding UTF-8 -Xlint:deprecation -cp $androidJar -d "$build\classes" $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] d8..."
$classFiles = @(Get-ChildItem -Recurse -Path "$build\classes" -Filter '*.class' | Select-Object -ExpandProperty FullName)
& "$bt\d8.bat" --release --min-api 33 --lib $androidJar --output "$build\dex" $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] package + zipalign..."
Push-Location "$build\dex"
try {
    & "$jdk\bin\jar.exe" uf "$build\unaligned.apk" classes.dex
    if ($LASTEXITCODE -ne 0) { throw "jar uf failed" }
} finally {
    Pop-Location
}
& "$bt\zipalign.exe" -f -p 4 "$build\unaligned.apk" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] sign + verify..."
$keystore = "$projectRoot\debug.keystore"
if (-not (Test-Path $keystore)) {
    & "$jdk\bin\keytool.exe" -genkeypair -v -keystore $keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}
$outApk = "$build\tv-numpad.apk"
& "$bt\apksigner.bat" sign --ks $keystore --ks-pass pass:android --key-pass pass:android --out $outApk "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }
& "$bt\apksigner.bat" verify --verbose $outApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "BUILD SUCCESS: $outApk"
Get-Item $outApk | Select-Object FullName, Length
