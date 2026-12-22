# =====================================================================
#  Musa Clio for Windows - build script for N4ASS
# =====================================================================
#  Run this from the build-kit folder:
#      cd C:\dev\musa-clio\build-kit
#      .\build.ps1
#
#  House rules baked into this script:
#   * It CHECKS first and names anything that is missing.
#   * It installs NOTHING silently. Every install is a decision point:
#     the script stops, shows the exact command, and waits for Alex.
#   * It is safe to run one step at a time: each STEP banner is a place
#     where the script can be Ctrl-C'd and re-run later; checks are
#     cheap and repeat.
#   * The updater signing keypair is generated HERE, on this machine,
#     and never leaves it (see STEP 4).
# =====================================================================

$ErrorActionPreference = 'Stop'
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$SrcTauri    = Join-Path $ProjectRoot 'src-tauri'
$ConfPath    = Join-Path $SrcTauri 'tauri.conf.json'
$KeysDir     = Join-Path $PSScriptRoot 'keys'
$KeyPath     = Join-Path $KeysDir 'musa-clio.key'
$PubKeyPath  = Join-Path $KeysDir 'musa-clio.key.pub'
$OutputDir   = Join-Path $ProjectRoot 'build-output'

function Step($text) {
    Write-Host ''
    Write-Host '============================================================' -ForegroundColor DarkYellow
    Write-Host "  $text" -ForegroundColor Yellow
    Write-Host '============================================================' -ForegroundColor DarkYellow
}

function Ok($text)   { Write-Host "  [ OK ]      $text" -ForegroundColor Green }
function Miss($text) { Write-Host "  [ MISSING ] $text" -ForegroundColor Red }

function Pause-Here($text) {
    Write-Host ''
    Write-Host "  >> $text" -ForegroundColor Cyan
    Read-Host  '     Press Enter to continue (or Ctrl-C to stop and handle it yourself)'
}

# ---------------------------------------------------------------------
Step 'STEP 0 - Where am I?'
Write-Host "  Project root : $ProjectRoot"
Write-Host "  Config       : $ConfPath"
if (-not (Test-Path $ConfPath)) {
    Miss 'tauri.conf.json not found - is the project copied in full?'
    throw 'Project layout incomplete. Copy the whole windows project folder first.'
}
Ok 'Project layout found.'

# ---------------------------------------------------------------------
Step 'STEP 1 - Rust toolchain (rustup, stable, MSVC)'
$rustc = Get-Command rustc -ErrorAction SilentlyContinue
$cargo = Get-Command cargo -ErrorAction SilentlyContinue
if ($rustc -and $cargo) {
    Ok ("rustc : " + (& rustc --version))
    Ok ("cargo : " + (& cargo --version))
} else {
    Miss 'Rust is not on PATH.'
    Write-Host '  Install it yourself with ONE of these, then re-run this script:'
    Write-Host '      winget install --id Rustlang.Rustup -e'
    Write-Host '  ...then, in a FRESH terminal:'
    Write-Host '      rustup default stable-msvc'
    Pause-Here 'Rust install is your call - the script will not do it for you.'
    throw 'Re-run build.ps1 after Rust is installed.'
}

# ---------------------------------------------------------------------
Step 'STEP 2 - Microsoft C++ Build Tools (Desktop development with C++)'
$vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
$vcInstall = $null
if (Test-Path $vswhere) {
    $vcInstall = & $vswhere -latest -products * `
        -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 `
        -property installationPath
}
if ($vcInstall) {
    Ok "VC++ tools found at: $vcInstall"
} else {
    Miss 'MSVC C++ tools not found (Tauri links against them).'
    Write-Host '  Install "Build Tools for Visual Studio" from Microsoft and tick'
    Write-Host '  the workload:  Desktop development with C++'
    Write-Host '  (A full Visual Studio install with that workload also counts.)'
    Pause-Here 'Build Tools install is your call - the script will not do it for you.'
    throw 'Re-run build.ps1 after the C++ Build Tools are installed.'
}

# ---------------------------------------------------------------------
Step 'STEP 3 - WebView2 runtime (verify only - never installed by this script)'
$wv2 = $null
$wv2Keys = @(
    'HKLM:\SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}',
    'HKCU:\SOFTWARE\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}'
)
foreach ($k in $wv2Keys) {
    try { $wv2 = (Get-ItemProperty -Path $k -Name pv -ErrorAction Stop).pv } catch { }
    if ($wv2) { break }
}
if ($wv2) {
    Ok "WebView2 runtime present, version $wv2"
} else {
    Miss 'WebView2 runtime not detected. Windows 11 normally ships it.'
    Write-Host '  Do NOT let any script fix this silently - the standalone'
    Write-Host '  WebView2 installer from Microsoft is the fix, as its own step.'
    Pause-Here 'WebView2 needs a decision before building.'
    throw 'Re-run build.ps1 once the WebView2 runtime is present.'
}

# ---------------------------------------------------------------------
Step 'STEP 4 - Tauri CLI (via cargo - no Node needed)'
$tauriVer = $null
try { $tauriVer = (& cargo tauri --version 2>$null) } catch { }
if ($tauriVer) {
    Ok "Tauri CLI: $tauriVer"
} else {
    Miss 'cargo tauri is not installed.'
    Write-Host '  One-time install (compiles for a while, that is normal):'
    Write-Host '      cargo install tauri-cli --version "^2"'
    Pause-Here 'Tauri CLI install is your call - run the command above, or Ctrl-C.'
    & cargo install tauri-cli --version '^2'
    Ok ("Tauri CLI now: " + (& cargo tauri --version))
}

# ---------------------------------------------------------------------
Step 'STEP 5 - Updater signing keypair (born on this machine, stays here)'
if ((Test-Path $KeyPath) -and (Test-Path $PubKeyPath)) {
    Ok 'Signing keypair already exists in build-kit\keys - reusing it.'
    Write-Host '     (Losing musa-clio.key means no installed copy can ever'
    Write-Host '      update again. Keep a backup somewhere safe.)'
} else {
    Write-Host '  No keypair yet. The next command generates one:'
    Write-Host '      cargo tauri signer generate -w build-kit\keys\musa-clio.key'
    Write-Host '  When it asks for a password, press Enter twice for a'
    Write-Host '  passwordless key (the build script expects that).'
    Pause-Here 'Keypair generation is a one-time, one-machine decision.'
    New-Item -ItemType Directory -Force -Path $KeysDir | Out-Null
    & cargo tauri signer generate -w $KeyPath
    Ok 'Keypair generated. BACK UP build-kit\keys\musa-clio.key somewhere safe.'
}

# The public key goes into the app so she can verify her own updates.
$pubKey = (Get-Content $PubKeyPath -Raw).Trim()
$conf = Get-Content $ConfPath -Raw | ConvertFrom-Json
if ($conf.plugins.updater.pubkey -ne $pubKey) {
    $conf.plugins.updater.pubkey = $pubKey
    $conf | ConvertTo-Json -Depth 12 | Set-Content -Path $ConfPath -Encoding UTF8
    Ok 'Public key written into tauri.conf.json (plugins.updater.pubkey).'
} else {
    Ok 'Public key in tauri.conf.json is already current.'
}

# The private key signs this build - this session only, never written down.
# NOTE (fixed Dec 21 night, after the first build compiled but failed at
# the signing step with "incorrect updater private key password"):
#   $env:TAURI_SIGNING_PRIVATE_KEY_PASSWORD = '' does NOT set an empty
#   password in Windows PowerShell 5.1 - assigning '' DELETES the variable.
#   Whether Tauri then prompts, assumes empty, or errors depends on the
#   shell, so the old line was a coin flip. The password is now set through
#   [Environment]::SetEnvironmentVariable(..., 'Process'), which can hold
#   a true empty value, and STEP 5B below proves the password against the
#   key BEFORE the long compile, not after it.
$keyContent = (Get-Content $KeyPath -Raw).Trim()
[Environment]::SetEnvironmentVariable('TAURI_SIGNING_PRIVATE_KEY', $keyContent, 'Process')

# ---------------------------------------------------------------------
Step 'STEP 5B - Prove the signing password BEFORE building (new)'
Write-Host '  Signing a throwaway file with the key costs seconds now and'
Write-Host '  saves a whole build that only fails at the signing step.'
$testFile = Join-Path $PSScriptRoot 'sign-test.txt'
'sign test' | Set-Content -Path $testFile -Encoding ASCII
$keyPassword = ''
$passwordOk = $false
try {
    & cargo tauri signer sign -f $KeyPath -p $keyPassword $testFile 2>$null | Out-Null
    if ($LASTEXITCODE -eq 0) { $passwordOk = $true }
} catch { }
if (-not $passwordOk) {
    Write-Host '  Empty password did not open this key. If you typed a password'
    Write-Host '  when the key was generated in STEP 5, enter that same one now'
    Write-Host '  (hidden, never written down anywhere):'
    $secure = Read-Host '  Key password' -AsSecureString
    $keyPassword = [Runtime.InteropServices.Marshal]::PtrToStringAuto(
        [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
    try {
        & cargo tauri signer sign -f $KeyPath -p $keyPassword $testFile 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { $passwordOk = $true }
    } catch { }
}
Remove-Item $testFile, "$testFile.sig" -ErrorAction SilentlyContinue
if (-not $passwordOk) {
    Miss 'Neither an empty password nor the one entered opens this key.'
    Write-Host '  Nothing is installed anywhere yet, so the clean fix is to'
    Write-Host '  regenerate the keypair: delete build-kit\keys\musa-clio.key'
    Write-Host '  and musa-clio.key.pub, re-run this script, and at STEP 5 press'
    Write-Host '  Enter twice for a passwordless key (or pick a password and'
    Write-Host '  remember it - it will be asked for at STEP 5B every build).'
    throw 'Signing password check failed - build stopped BEFORE compiling.'
}
[Environment]::SetEnvironmentVariable('TAURI_SIGNING_PRIVATE_KEY_PASSWORD', $keyPassword, 'Process')
Ok 'Signing password proven against the key. Build can sign.'

# ---------------------------------------------------------------------
Step 'STEP 6 - Build (cargo tauri build)'
Write-Host '  First build downloads the crates and takes a while.'
Write-Host '  Later builds are fast. Building now...'
Push-Location $ProjectRoot
try {
    & cargo tauri build
    if ($LASTEXITCODE -ne 0) { throw "cargo tauri build failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}
Ok 'Build finished.'

# ---------------------------------------------------------------------
Step 'STEP 7 - Collect the artifacts into build-output'
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$releaseDir = Join-Path $SrcTauri 'target\release'

$portable = Join-Path $releaseDir 'musa-clio.exe'
if (Test-Path $portable) {
    Copy-Item $portable (Join-Path $OutputDir 'Musa Clio.exe') -Force
    Ok 'Portable exe : build-output\Musa Clio.exe'
} else {
    Miss "Portable exe not found at $portable"
}

$nsisDir = Join-Path $releaseDir 'bundle\nsis'
$setup = Get-ChildItem -Path $nsisDir -Filter '*setup.exe' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($setup) {
    Copy-Item $setup.FullName (Join-Path $OutputDir $setup.Name) -Force
    Ok "NSIS installer : build-output\$($setup.Name)"
    $sig = "$($setup.FullName).sig"
    if (Test-Path $sig) {
        Copy-Item $sig (Join-Path $OutputDir "$($setup.Name).sig") -Force
        Ok "Updater signature : build-output\$($setup.Name).sig"

        # The update feed for this release. Alex: replace the url with the
        # real download address once the installer is uploaded somewhere.
        $feed = [ordered]@{
            version = $conf.version
            notes   = ''
            pub_date = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
            platforms = [ordered]@{
                'windows-x86_64' = [ordered]@{
                    signature = (Get-Content $sig -Raw).Trim()
                    url       = 'EDIT-ME: full URL of this installer'
                }
            }
        }
        $feed | ConvertTo-Json -Depth 8 | Set-Content -Path (Join-Path $OutputDir 'latest.json') -Encoding UTF8
        Ok 'Update feed : build-output\latest.json (edit its url before uploading)'
    } else {
        Miss 'Updater .sig file not found next to the installer - was createUpdaterArtifacts on?'
    }
} else {
    Miss "NSIS installer not found under $nsisDir"
}

Write-Host ''
Write-Host '  Done. Everything Musa Clio made is in build-output.' -ForegroundColor Green
Write-Host '  Smoke test next: run the portable exe, make two profiles, sign'
Write-Host '  into both, sign out of one - the other must not notice. Restart'
Write-Host '  the app - everyone should still be home.'
