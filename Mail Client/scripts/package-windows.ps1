param(
    [Parameter(Mandatory = $true)][string]$Version,
    [Parameter(Mandatory = $true)][string]$ConfigDir,
    [switch]$AppImageOnly,
    [switch]$Offline,
    [string]$OutputRoot = 'build'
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
    $clientRoot = (Get-Location).Path
    $buildRoot = [IO.Path]::GetFullPath((Join-Path $clientRoot 'build'))
    $releaseRoot = if ([IO.Path]::IsPathRooted($OutputRoot)) {
        [IO.Path]::GetFullPath($OutputRoot)
    } else {
        [IO.Path]::GetFullPath((Join-Path $clientRoot $OutputRoot))
    }
    $releaseRoot = $releaseRoot.TrimEnd([IO.Path]::DirectorySeparatorChar, [IO.Path]::AltDirectorySeparatorChar)
    $buildPrefix = $buildRoot + [IO.Path]::DirectorySeparatorChar
    if (-not $releaseRoot.Equals($buildRoot, [StringComparison]::OrdinalIgnoreCase) -and
        -not $releaseRoot.StartsWith($buildPrefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'OutputRoot must resolve inside Mail Client/build.'
    }
    # Reject existing junctions/symlinks or files on the output path before
    # creating directories or removing previous package output.
    function Assert-PackageDirectory([string]$path) {
        $current = $path
        while ($true) {
            $item = Get-Item -LiteralPath $current -Force -ErrorAction SilentlyContinue
            if ($null -ne $item -and
                (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint))) {
                throw 'Package output path must contain ordinary directories only.'
            }
            if ($current.Equals($buildRoot, [StringComparison]::OrdinalIgnoreCase)) { break }
            $current = [IO.Path]::GetDirectoryName($current)
        }
    }
    $imageDir = Join-Path $releaseRoot 'windows-app-image'
    $outDir = Join-Path $releaseRoot 'windows-release'
    Assert-PackageDirectory $imageDir
    Assert-PackageDirectory $outDir

    $javaHome = $env:JAVA_HOME
    if ([string]::IsNullOrWhiteSpace($javaHome)) { throw 'JAVA_HOME must point to JDK 21.' }
    $jpackage = Join-Path $javaHome 'bin/jpackage.exe'
    $jar = Join-Path $javaHome 'bin/jar.exe'
    $java = Join-Path $javaHome 'bin/java.exe'
    $javac = Join-Path $javaHome 'bin/javac.exe'
    if (-not (Test-Path -LiteralPath $jpackage)) { throw 'JDK with jpackage is required.' }

    $gradleArgs = @('--no-daemon', 'installDist', "-PreleaseConfigDir=$config")
    if ($Offline) { $gradleArgs += '--offline' }
    & .\gradlew.bat @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw 'Client build failed.' }
    Assert-PackageDirectory $imageDir
    Assert-PackageDirectory $outDir
    [IO.Directory]::CreateDirectory($releaseRoot) | Out-Null

    $inputDir = (Resolve-Path 'build/install/mail-client/lib').Path
    $mainJar = @(Get-ChildItem -LiteralPath $inputDir -Filter 'mail-client-*.jar' -File)
    if ($mainJar.Count -ne 1) { throw 'Expected exactly one application JAR.' }
    $entries = & $jar tf $mainJar[0].FullName
    if ($LASTEXITCODE -ne 0 -or $entries -notcontains 'release/mailapp.cer' -or
        $entries -notcontains 'release/server-url.txt') { throw 'Release configuration missing from JAR.' }

    # Exercise the actual packaged client configuration with a clean user profile.
    $verifyDir = Join-Path $releaseRoot ("release-config-check-" + [Guid]::NewGuid())
    New-Item -ItemType Directory -Path $verifyDir | Out-Null
    try {
        & $java --class-path "$inputDir/*" "-Dmailclient.config.dir=$verifyDir" 'scripts/VerifyReleaseConfig.java' $url $certPath
        if ($LASTEXITCODE -ne 0) { throw 'Packaged client configuration verification failed.' }
    } finally {
        Remove-Item -LiteralPath $verifyDir -Recurse -Force
    }

    foreach ($dir in @($imageDir, $outDir)) {
        if (Test-Path -LiteralPath $dir) { Remove-Item -LiteralPath $dir -Recurse -Force }
        New-Item -ItemType Directory -Path $dir | Out-Null
    }

    $imageArgs = @(
        '--type', 'app-image', '--name', 'VeyraMail', '--app-version', $Version,
        '--vendor', 'VeyraMail', '--description', 'VeyraMail Desktop Client',
        '--input', $inputDir, '--main-jar', $mainJar[0].Name, '--main-class', 'com.mailapp.client.Main',
        '--icon', 'src/main/resources/icons/veyra.ico',
        '--add-modules', 'java.se,jdk.crypto.ec,jdk.charsets,jdk.localedata,jdk.unsupported',
        # Keep the bundled java launcher so the DPAPI probe can run against the
        # actual linked runtime. The default jpackage options strip native commands.
        '--jlink-options', '--strip-debug --no-man-pages --no-header-files',
        '--dest', $imageDir
    )
    & $jpackage @imageArgs
    if ($LASTEXITCODE -ne 0) { throw 'jpackage application image failed.' }
    $appImage = Join-Path $imageDir 'VeyraMail'
    if (-not (Test-Path (Join-Path $appImage 'VeyraMail.exe')) -or
        -not (Test-Path (Join-Path $appImage 'runtime/bin/java.dll'))) {
        throw 'Generated application image is incomplete.'
    }
    # Compile the fixture using the build JDK, then run it with the packaged
    # Java runtime and packaged JNA JARs. This needs no credentials or network.
    $imageJava = Join-Path $appImage 'runtime/bin/java.exe'
    if (-not (Test-Path -LiteralPath $imageJava -PathType Leaf)) {
        throw 'Packaged runtime launcher is missing.'
    }
    $probeDir = Join-Path $releaseRoot ("release-dpapi-check-" + [Guid]::NewGuid())
    New-Item -ItemType Directory -Path $probeDir | Out-Null
    try {
        & $javac --release 21 --class-path "$inputDir/*" -d $probeDir 'scripts/VerifyPackagedDpapi.java'
        if ($LASTEXITCODE -ne 0) { throw 'DPAPI verification probe compilation failed.' }
        $packagedLib = Join-Path $appImage 'app'
        & $imageJava --class-path "$packagedLib/*;$probeDir" VerifyPackagedDpapi
        if ($LASTEXITCODE -ne 0) { throw 'Packaged runtime DPAPI verification failed.' }
    } finally {
        Remove-Item -LiteralPath $probeDir -Recurse -Force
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
