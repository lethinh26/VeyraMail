param(
    [Parameter(Mandatory = $true)][string]$Version,
    [Parameter(Mandatory = $true)][string]$ConfigDir,
    [switch]$AppImageOnly
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

if ($Version -notmatch '^(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,4})$' -or
    [int]$Matches[1] -gt 255 -or [int]$Matches[2] -gt 255 -or [int]$Matches[3] -gt 65535) {
    throw 'Version must be a Windows-compatible MAJOR.MINOR.PATCH (255.255.65535 maximum).'
}

$config = (Resolve-Path -LiteralPath $ConfigDir).Path
$url = (Get-Content -LiteralPath (Join-Path $config 'server-url.txt') -Raw).Trim()
if ($url -notmatch '^https://(\[[0-9a-fA-F:]+\]|[a-zA-Z0-9.-]+):[0-9]{1,5}$') {
    throw 'Release configuration requires a normalized HTTPS endpoint with an explicit port.'
}
$certPath = Join-Path $config 'mailapp.cer'
if (-not (Test-Path -LiteralPath $certPath -PathType Leaf)) {
    throw 'Missing public server certificate.'
}

Push-Location (Join-Path $PSScriptRoot '..')
try {
    $javaHome = $env:JAVA_HOME
    if ([string]::IsNullOrWhiteSpace($javaHome)) { throw 'JAVA_HOME must point to JDK 21.' }
    $jpackage = Join-Path $javaHome 'bin/jpackage.exe'
    $jar = Join-Path $javaHome 'bin/jar.exe'
    $java = Join-Path $javaHome 'bin/java.exe'
    if (-not (Test-Path -LiteralPath $jpackage)) { throw 'JDK with jpackage is required.' }

    & .\gradlew.bat --no-daemon installDist "-PreleaseConfigDir=$config"
    if ($LASTEXITCODE -ne 0) { throw 'Client build failed.' }

    $inputDir = (Resolve-Path 'build/install/mail-client/lib').Path
    $mainJar = @(Get-ChildItem -LiteralPath $inputDir -Filter 'mail-client-*.jar' -File)
    if ($mainJar.Count -ne 1) { throw 'Expected exactly one application JAR.' }
    $entries = & $jar tf $mainJar[0].FullName
    if ($LASTEXITCODE -ne 0 -or $entries -notcontains 'release/mailapp.cer' -or
        $entries -notcontains 'release/server-url.txt') { throw 'Release configuration missing from JAR.' }

    # Exercise the actual packaged client configuration with a clean user profile.
    $verifyDir = Join-Path (Get-Location).Path ("build/release-config-check-" + [Guid]::NewGuid())
    New-Item -ItemType Directory -Path $verifyDir | Out-Null
    try {
        & $java --class-path "$inputDir/*" "-Dmailclient.config.dir=$verifyDir" 'scripts/VerifyReleaseConfig.java' $url $certPath
        if ($LASTEXITCODE -ne 0) { throw 'Packaged client configuration verification failed.' }
    } finally {
        Remove-Item -LiteralPath $verifyDir -Recurse -Force
    }

    $imageDir = Join-Path (Get-Location).Path 'build/windows-app-image'
    $outDir = Join-Path (Get-Location).Path 'build/windows-release'
    foreach ($dir in @($imageDir, $outDir)) {
        if (Test-Path -LiteralPath $dir) { Remove-Item -LiteralPath $dir -Recurse -Force }
        New-Item -ItemType Directory -Path $dir | Out-Null
    }

    $imageArgs = @(
        '--type', 'app-image', '--name', 'VeyraMail', '--app-version', $Version,
        '--vendor', 'VeyraMail', '--description', 'VeyraMail Desktop Client',
        '--input', $inputDir, '--main-jar', $mainJar[0].Name, '--main-class', 'com.mailapp.client.Main',
        '--icon', 'src/main/resources/icons/veyra.ico',
        '--add-modules', 'java.se,jdk.crypto.ec,jdk.charsets,jdk.localedata', '--dest', $imageDir
    )
    & $jpackage @imageArgs
    if ($LASTEXITCODE -ne 0) { throw 'jpackage application image failed.' }
    $appImage = Join-Path $imageDir 'VeyraMail'
    if (-not (Test-Path (Join-Path $appImage 'VeyraMail.exe')) -or
        -not (Test-Path (Join-Path $appImage 'runtime/bin/java.dll'))) {
        throw 'Generated application image is incomplete.'
    }
    if ($AppImageOnly) { Write-Host "Verified application image: $appImage"; return }

    # JDK 21 requires WiX 3.x for Windows native installer generation.
    if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue) -or
        -not (Get-Command light.exe -ErrorAction SilentlyContinue)) {
        throw 'WiX Toolset 3.x (candle.exe/light.exe) must be on PATH.'
    }
    $installerArgs = @(
        '--type', 'exe', '--name', 'VeyraMail', '--app-version', $Version,
        '--vendor', 'VeyraMail', '--description', 'VeyraMail Desktop Client',
        '--app-image', $appImage, '--dest', $outDir,
        '--win-menu', '--win-menu-group', 'VeyraMail', '--win-shortcut', '--win-dir-chooser',
        '--win-per-user-install', '--win-upgrade-uuid', 'b1da83be-fc35-4e1c-91ba-350f91fa3b16'
    )
    & $jpackage @installerArgs
    if ($LASTEXITCODE -ne 0) { throw 'jpackage EXE installer failed.' }
    $installers = @(Get-ChildItem -LiteralPath $outDir -Filter '*.exe' -File)
    if ($installers.Count -ne 1 -or $installers[0].Length -le 0) { throw 'Expected one nonempty EXE installer.' }
    $asset = "VeyraMail-$Version-windows-x64.exe"
    Rename-Item -LiteralPath $installers[0].FullName -NewName $asset
    $hash = (Get-FileHash -LiteralPath (Join-Path $outDir $asset) -Algorithm SHA256).Hash.ToLowerInvariant()
    [System.IO.File]::WriteAllText((Join-Path $outDir "$asset.sha256"),
        ("$hash  $asset" + [char]10), [System.Text.Encoding]::ASCII)
    Write-Host "Built Windows installer and SHA-256 checksum: $asset"
} finally {
    Pop-Location
}
