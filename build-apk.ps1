param(
    [string] $AndroidJar = "C:\Users\PC WHITE WOLF\Documents\ChatGPT\project\.app-japones-work\android-sdk\platform\android-35\android.jar",
    [string] $BuildTools = "C:\Users\PC WHITE WOLF\Documents\ChatGPT\project\.app-japones-work\android-sdk\build-tools\android-15",
    [string] $Keystore = "",
    [string] $OutputApk = "",
    [switch] $CoreOnly,
    [switch] $Release
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$projectRoot = (Resolve-Path -LiteralPath $PSScriptRoot).Path
if (-not $OutputApk) {
    $OutputApk = Join-Path $projectRoot 'LienzoApp-v1.2.0.apk'
} else {
    $OutputApk = [IO.Path]::GetFullPath($OutputApk, (Get-Location).Path)
}

function Invoke-Step([string] $Exe, [string[]] $StepArgs) {
    & $Exe @StepArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Falló '$Exe' con código de salida $LASTEXITCODE."
    }
}

$tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd([IO.Path]::DirectorySeparatorChar)
$buildDir = Join-Path $tempRoot ('lienzo-build-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $buildDir | Out-Null

try {
    # =========================================================================
    # ETAPA 1: Compilar lienzo-core.jar SIN android.jar + ejecutar CoreTestRunner
    # =========================================================================
    $coreSrcDir = Join-Path $projectRoot 'core\src'
    $coreTestDir = Join-Path $projectRoot 'core\test'
    $coreClasses = Join-Path $buildDir 'core-classes'
    $testClasses = Join-Path $buildDir 'test-classes'
    New-Item -ItemType Directory -Path $coreClasses, $testClasses | Out-Null

    $coreSources = @(Get-ChildItem -LiteralPath $coreSrcDir -Filter '*.java' -File -Recurse | ForEach-Object { $_.FullName })
    if ($coreSources.Count -eq 0) { throw "No se encontraron fuentes Java en $coreSrcDir" }

    # Verificación automatizada: cero importaciones android.* en el núcleo portable.
    foreach ($file in $coreSources) {
        $text = Get-Content -LiteralPath $file -Raw -Encoding utf8
        if ($text -match '(?m)^\s*import\s+android\.') {
            throw "Fuga de dependencia prohibida (import android.*) en núcleo portable: $file"
        }
    }

    $coreArgFile = Join-Path $buildDir 'core-sources.txt'
    $coreSources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' } | Set-Content -LiteralPath $coreArgFile -Encoding ascii

    Write-Host "[Etapa 1] Compilando lienzo-core (Java 11 puro, sin android.jar)..."
    Invoke-Step 'javac.exe' @('--release', '11', '-encoding', 'UTF-8', '-d', $coreClasses, "@$coreArgFile")

    $coreJar = Join-Path $buildDir 'lienzo-core.jar'
    Invoke-Step 'jar.exe' @('cf', $coreJar, '-C', $coreClasses, '.')

    $testSources = @(Get-ChildItem -LiteralPath $coreTestDir -Filter '*.java' -File -Recurse | ForEach-Object { $_.FullName })
    if ($testSources.Count -gt 0) {
        $testArgFile = Join-Path $buildDir 'test-sources.txt'
        $testSources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' } | Set-Content -LiteralPath $testArgFile -Encoding ascii
        Write-Host "[Etapa 1] Compilando y ejecutando CoreTestRunner en JVM..."
        Invoke-Step 'javac.exe' @('--release', '11', '-encoding', 'UTF-8', '-classpath', $coreJar, '-d', $testClasses, "@$testArgFile")
        Invoke-Step 'java.exe' @('-cp', "$coreJar;$testClasses", 'mx.lienzo.core.CoreTestRunner')
    }

    if ($CoreOnly) {
        Write-Host "[Etapa 1] Modo -CoreOnly completado con éxito."
        return
    }

    # =========================================================================
    # ETAPA 2: Verificar i18n, compilar recursos + lienzo-android y firmar APK
    # =========================================================================
    if (-not (Test-Path -LiteralPath $AndroidJar)) { throw "No se encontró android.jar en: $AndroidJar" }
    if (-not (Test-Path -LiteralPath $BuildTools)) { throw "No se encontró BuildTools en: $BuildTools" }
    $androidPlatform = (Resolve-Path -LiteralPath $AndroidJar).Path
    $androidTools = (Resolve-Path -LiteralPath $BuildTools).Path

    $androidDir = Join-Path $projectRoot 'android'
    $resDir = Join-Path $androidDir 'res'
    $manifest = Join-Path $androidDir 'AndroidManifest.xml'

    # Verificación automatizada de paridad de claves ES/EN en strings.xml.
    [xml] $enXml = Get-Content -LiteralPath (Join-Path $resDir 'values\strings.xml') -Encoding utf8
    [xml] $esXml = Get-Content -LiteralPath (Join-Path $resDir 'values-es\strings.xml') -Encoding utf8
    $enKeys = @($enXml.resources.string | ForEach-Object { $_.name })
    $esKeys = @($esXml.resources.string | ForEach-Object { $_.name })
    $missingEs = $enKeys | Where-Object { $_ -notin $esKeys }
    $missingEn = $esKeys | Where-Object { $_ -notin $enKeys }
    if ($missingEs.Count -gt 0) { throw "Faltan claves en values-es/strings.xml: $($missingEs -join ', ')" }
    if ($missingEn.Count -gt 0) { throw "Faltan claves en values/strings.xml: $($missingEn -join ', ')" }
    Write-Host "[Etapa 2] Paridad i18n verificada ($($enKeys.Count) cadenas ES/EN)."

    $resZip = Join-Path $buildDir 'compiled-res.zip'
    $genDir = Join-Path $buildDir 'gen'
    $androidClasses = Join-Path $buildDir 'android-classes'
    $mergedClasses = Join-Path $buildDir 'merged-classes'
    $dexDir = Join-Path $buildDir 'dex'
    $unaligned = Join-Path $buildDir 'unaligned.apk'
    $aligned = Join-Path $buildDir 'aligned.apk'
    $signed = Join-Path $buildDir 'signed.apk'
    New-Item -ItemType Directory -Path $genDir, $androidClasses, $mergedClasses, $dexDir | Out-Null

    $aapt2 = Join-Path $androidTools 'aapt2.exe'
    Write-Host "[Etapa 2] Compilando y enlazando recursos con aapt2 (generando R.java)..."
    Invoke-Step $aapt2 @('compile', '--dir', $resDir, '-o', $resZip)
    Invoke-Step $aapt2 @('link', '-I', $androidPlatform, '--manifest', $manifest, '--java', $genDir, '-o', $unaligned, $resZip)

    $androidSources = @(Get-ChildItem -LiteralPath (Join-Path $androidDir 'src') -Filter '*.java' -File -Recurse | ForEach-Object { $_.FullName })
    $genSources = @(Get-ChildItem -LiteralPath $genDir -Filter '*.java' -File -Recurse | ForEach-Object { $_.FullName })
    $allAndroidSources = $androidSources + $genSources
    $androidArgFile = Join-Path $buildDir 'android-sources.txt'
    $allAndroidSources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' } | Set-Content -LiteralPath $androidArgFile -Encoding ascii

    Write-Host "[Etapa 2] Compilando lienzo-android ($($allAndroidSources.Count) fuentes Java)..."
    Invoke-Step 'javac.exe' @('--release', '11', '-encoding', 'UTF-8', '-classpath', "$androidPlatform;$coreJar", '-d', $androidClasses, "@$androidArgFile")

    # Empaquetar core + android en un único all-classes.jar para invocar d8.jar directo sin topar con cmd.exe.
    Copy-Item -Path (Join-Path $coreClasses '*') -Destination $mergedClasses -Recurse -Force
    Copy-Item -Path (Join-Path $androidClasses '*') -Destination $mergedClasses -Recurse -Force
    $allClassesJar = Join-Path $buildDir 'all-classes.jar'
    Invoke-Step 'jar.exe' @('cf', $allClassesJar, '-C', $mergedClasses, '.')

    $d8Jar = Join-Path $androidTools 'lib\d8.jar'
    if (-not (Test-Path -LiteralPath $d8Jar)) { throw "No se encontró d8.jar en: $d8Jar" }
    $d8Args = @('-Xmx1024M', '-Xss1m', '-cp', $d8Jar, 'com.android.tools.r8.D8', '--min-api', '31', '--lib', $androidPlatform, '--output', $dexDir)
    if ($Release) { $d8Args += '--release' } else { $d8Args += '--debug' }
    $d8Args += $allClassesJar
    Write-Host "[Etapa 2] Generando DEX (min-api 31) con d8.jar..."
    Invoke-Step 'java.exe' $d8Args

    # Inyectar classes*.dex en el APK preservando resources.arsc sin comprimir.
    $dexFiles = @(Get-ChildItem -LiteralPath $dexDir -Filter 'classes*.dex' -File)
    if ($dexFiles.Count -eq 0) { throw "d8 no produjo ningún archivo classes*.dex" }
    $apkZip = [IO.Compression.ZipFile]::Open($unaligned, [IO.Compression.ZipArchiveMode]::Update)
    try {
        foreach ($dex in $dexFiles) {
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apkZip, $dex.FullName, $dex.Name) | Out-Null
        }
    } finally {
        $apkZip.Dispose()
    }

    # Alinear y verificar zipalign (Android 15 exige resources.arsc alineado a 4 bytes y sin comprimir).
    $zipalign = Join-Path $androidTools 'zipalign.exe'
    Invoke-Step $zipalign @('-f', '4', $unaligned, $aligned)
    Invoke-Step $zipalign @('-c', '4', $aligned)

    # Resolver keystore (separado del repo: debug autogenerado; release exige keystore y variable de entorno).
    $signingDir = Join-Path (Split-Path -Parent $projectRoot) '.lienzo-signing'
    $keyAlias = 'lienzo'
    $passEnvName = 'LIENZO_APK_SIGNING_PASSWORD'

    if ($Release) {
        if (-not $Keystore -or -not (Test-Path -LiteralPath $Keystore)) {
            throw "En modo -Release debes proporcionar un -Keystore existente."
        }
        if (-not $env:LIENZO_APK_SIGNING_PASSWORD) {
            throw "En modo -Release debes definir la variable de entorno $passEnvName."
        }
        $signingStore = (Resolve-Path -LiteralPath $Keystore).Path
        $ksPassArg = "env:$passEnvName"
    } else {
        if (-not $Keystore) {
            New-Item -ItemType Directory -Path $signingDir -Force | Out-Null
            $signingStore = Join-Path $signingDir 'lienzo-debug.jks'
        } else {
            $signingStore = [IO.Path]::GetFullPath($Keystore, (Get-Location).Path)
        }
        $devPass = if ($env:LIENZO_APK_SIGNING_PASSWORD) { $env:LIENZO_APK_SIGNING_PASSWORD } else { 'lienzo-local-dev-pass' }
        if (-not (Test-Path -LiteralPath $signingStore)) {
            Write-Host "[Etapa 2] Generando keystore de desarrollo local en $signingStore..."
            Invoke-Step 'keytool.exe' @(
                '-genkeypair', '-v', '-keystore', $signingStore, '-storetype', 'PKCS12',
                '-alias', $keyAlias, '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000',
                '-storepass', $devPass, '-keypass', $devPass,
                '-dname', 'CN=LienzoApp Dev, OU=Local, O=LienzoApp, L=Monterrey, ST=NL, C=MX'
            )
        }
        $env:LIENZO_BUILD_TEMP_PASS = $devPass
        $ksPassArg = 'env:LIENZO_BUILD_TEMP_PASS'
    }

    Write-Host "[Etapa 2] Firmando y verificando APK..."
    $apksigner = Join-Path $androidTools 'apksigner.bat'
    Invoke-Step $apksigner @('sign', '--v2-signing-enabled', 'true', '--v3-signing-enabled', 'true', '--ks', $signingStore, '--ks-key-alias', $keyAlias, '--ks-pass', $ksPassArg, '--out', $signed, $aligned)
    Invoke-Step $apksigner @('verify', '--verbose', $signed)

    # Validación final de integridad del ZIP APK (cero '\', presencia de classes.dex y resources.arsc).
    $checkZip = [IO.Compression.ZipFile]::OpenRead($signed)
    try {
        foreach ($entry in $checkZip.Entries) {
            if ($entry.FullName.Contains('\')) { throw "Ruta ZIP inválida con backslash: $($entry.FullName)" }
        }
        foreach ($required in @('classes.dex', 'resources.arsc', 'AndroidManifest.xml')) {
            $e = $checkZip.GetEntry($required)
            if ($null -eq $e -or $e.Length -eq 0) { throw "El APK firmado no contiene $required" }
        }
    } finally {
        $checkZip.Dispose()
    }

    Copy-Item -LiteralPath $signed -Destination $OutputApk -Force
    $sizeKb = [Math]::Round((Get-Item -LiteralPath $OutputApk).Length / 1024.0, 1)
    Write-Host "[OK] APK generado y verificado: $OutputApk ($sizeKb KB)"
} finally {
    Remove-Item Env:\LIENZO_BUILD_TEMP_PASS -ErrorAction SilentlyContinue
    if (Test-Path -LiteralPath $buildDir) {
        Remove-Item -LiteralPath $buildDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
