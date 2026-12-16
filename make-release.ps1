# Copyright 2026 UsuCap.io
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# Builds the signed HUD Bridge APK for a GitHub release, plus its SHA-256 file.
#
#   powershell -ExecutionPolicy Bypass -File .\make-release.ps1
#
# The key lives in %USERPROFILE%\keys\hud-bridge with password.txt beside it, like the Panko key; the script reads it
# from there. Without password.txt it asks for the password. With no key at all, it creates one and asks you to
# choose a password, which it does not save.
# Keep a copy of the key file and its password somewhere other than this PC: without them no update can be signed,
# and Android refuses to install an update signed with a different key over the old app.

$ErrorActionPreference = 'Stop'
$keyDir = Join-Path $env:USERPROFILE 'keys\hud-bridge'
$key = Join-Path $keyDir 'hud-bridge-release.jks'
$alias = 'hud-bridge'
$passFile = Join-Path $keyDir 'password.txt'
$outDir = Join-Path $PSScriptRoot 'release'

if ($key.StartsWith($PSScriptRoot, [System.StringComparison]::OrdinalIgnoreCase)) { throw 'The key must not live inside the project.' }

$keytool = 'keytool'
if ($env:JAVA_HOME) { $keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe' }

function Read-Password([string]$prompt) {
    $secure = Read-Host $prompt -AsSecureString
    [System.Net.NetworkCredential]::new('', $secure).Password
}

# apksigner from the newest Android build tools, to check the result.
function Find-ApkSigner {
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $tools = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory -ErrorAction SilentlyContinue |
        Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } -Descending
    foreach ($t in $tools) {
        $bat = Join-Path $t.FullName 'apksigner.bat'
        if (Test-Path $bat) { return $bat }
    }
    return $null
}

$version = (Select-String -Path (Join-Path $PSScriptRoot 'app\build.gradle.kts') -Pattern 'versionName = "(.+)"').Matches[0].Groups[1].Value
if (-not $version) { throw 'No versionName found in app\build.gradle.kts.' }

try {
    if ((Test-Path $key) -and (Test-Path $passFile)) {
        # Same layout as the Panko key: the password sits beside the key, outside git and outside OneDrive.
        $env:HUD_BRIDGE_STORE_PASSWORD = (Get-Content -Raw $passFile).Trim()
    } elseif (Test-Path $key) {
        $env:HUD_BRIDGE_STORE_PASSWORD = Read-Password 'Password of the HUD Bridge release key'
    } else {
        Write-Host "No release key yet, so this creates one at $key"
        Write-Host 'Choose a password of at least 8 characters and save it in your password manager.'
        $first = Read-Password 'New password'
        if ($first.Length -lt 8) { throw 'The password needs at least 8 characters. Nothing was created.' }
        if ($first -cne (Read-Password 'Same password again')) { throw 'The two passwords differ. Nothing was created.' }
        $env:HUD_BRIDGE_STORE_PASSWORD = $first
        New-Item -ItemType Directory -Force $keyDir | Out-Null
        & $keytool -genkeypair -keystore $key -storetype PKCS12 -alias $alias -keyalg RSA -keysize 4096 -validity 10950 `
            -dname 'CN=UsuCap.io' -storepass:env HUD_BRIDGE_STORE_PASSWORD -keypass:env HUD_BRIDGE_STORE_PASSWORD
        if ($LASTEXITCODE -ne 0) { throw 'Could not create the key.' }
        Write-Host "Key created: $key"
        Write-Host 'Back it up now, with its password, somewhere other than this PC.'
    }

    $env:HUD_BRIDGE_KEYSTORE = $key
    $env:HUD_BRIDGE_KEY_ALIAS = $alias
    Push-Location $PSScriptRoot
    try {
        & .\gradlew.bat --console=plain --no-daemon ':app:testDebugUnitTest' ':app:assembleRelease'
        if ($LASTEXITCODE -ne 0) { throw 'The build failed. A wrong password is the usual reason; the lines above say more.' }
    } finally { Pop-Location }

    $built = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-release.apk'
    if (-not (Test-Path $built)) { throw "No signed APK at $built. Was the key found?" }
    New-Item -ItemType Directory -Force $outDir | Out-Null
    $name = "HUD-Bridge-$version.apk"
    $target = Join-Path $outDir $name
    Copy-Item $built $target -Force

    $signer = Find-ApkSigner
    if ($signer) {
        & $signer verify --print-certs $target | Select-String 'Signer #1 certificate (DN|SHA-256)'
        if ($LASTEXITCODE -ne 0) { throw 'apksigner says the APK is not signed properly.' }
    } else {
        Write-Warning 'apksigner not found, so the signature was not checked.'
    }

    # Same format as sha256sum, so "sha256sum -c" works on Linux and macOS too.
    $hash = (Get-FileHash $target -Algorithm SHA256).Hash.ToLowerInvariant()
    [System.IO.File]::WriteAllText("$target.sha256", "$hash  $name`n")

    Write-Host ''
    Write-Host "Ready for the GitHub release:"
    Write-Host "  $target"
    Write-Host "  $target.sha256"
    Write-Host "  SHA-256: $hash"
} finally {
    Remove-Item Env:HUD_BRIDGE_STORE_PASSWORD, Env:HUD_BRIDGE_KEYSTORE, Env:HUD_BRIDGE_KEY_ALIAS -ErrorAction SilentlyContinue
}
