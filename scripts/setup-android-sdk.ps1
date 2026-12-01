# Party Night: terminal-only Android SDK setup for Windows (no Android Studio needed).
#
# Run from the project folder:
#   powershell -ExecutionPolicy Bypass -File scripts\setup-android-sdk.ps1
#
# What it does (safe to re-run; finished steps are skipped):
#   1. Finds a JDK 17+ and sets JAVA_HOME for your user account
#   2. Downloads Google's Android command-line tools into %LOCALAPPDATA%\Android\Sdk
#   3. Accepts the SDK licenses (you can read them with: sdkmanager --licenses)
#   4. Installs the packages this project builds with (platform 37.2, NDK, CMake, adb)
#   5. Sets ANDROID_HOME for your user account and writes local.properties

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue' # Invoke-WebRequest is ~10x faster without the progress bar

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$ToolsUrl = 'https://dl.google.com/android/repository/commandlinetools-win-16111833_latest.zip' # cmdline-tools 23.0
$Packages = @(
    'platform-tools',            # adb, to install the app on your phone
    'platforms;android-37.2',    # compileSdk 37 (minor 2)
    'build-tools;36.0.0',        # default for AGP 9.5
    'ndk;30.0.16248370',         # builds the C++ emulator bridge
    'cmake;4.1.2'
)

function Step($text) { Write-Host "`n==> $text" -ForegroundColor Cyan }

# Returns the major Java version of a java.exe, or 0 if it can't run.
function Get-JavaMajor([string]$javaExe) {
    if (-not (Test-Path $javaExe)) { return 0 }
    # cmd /c keeps Windows PowerShell 5.1 from treating java's stderr output as an error
    $out = cmd /c "`"$javaExe`" -version 2>&1" | Out-String
    if ($out -match 'version "1\.(\d+)') { return [int]$Matches[1] }   # 1.8 -> 8
    if ($out -match 'version "(\d+)') { return [int]$Matches[1] }      # 17.0.x -> 17
    return 0
}

# --- 1. Java ----------------------------------------------------------------------------------
Step 'Looking for Java 17 or newer'
$candidates = @()
if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
$candidates += Get-ChildItem 'C:\Program Files\Java', 'C:\Program Files\Eclipse Adoptium', 'C:\Program Files\Microsoft' `
    -Directory -Filter 'jdk*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | ForEach-Object FullName
$candidates += 'C:\Program Files\Android\Android Studio\jbr'

$JavaHome = $null
foreach ($dir in $candidates) {
    $major = Get-JavaMajor (Join-Path $dir 'bin\java.exe')
    if ($major -ge 17) { $JavaHome = $dir; Write-Host "Using Java $major at $dir"; break }
}
if (-not $JavaHome) {
    throw 'No JDK 17+ found. Install one (e.g. winget install Microsoft.OpenJDK.21) and run this script again.'
}
$env:JAVA_HOME = $JavaHome
[Environment]::SetEnvironmentVariable('JAVA_HOME', $JavaHome, 'User')

# --- 2. Command-line tools --------------------------------------------------------------------
$SdkManager = Join-Path $SdkRoot 'cmdline-tools\latest\bin\sdkmanager.bat'
if (Test-Path $SdkManager) {
    Step "Android command-line tools already installed in $SdkRoot"
} else {
    Step "Downloading Android command-line tools to $SdkRoot"
    $tmp = Join-Path $env:TEMP 'partynight-cmdline-tools'
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Path $tmp | Out-Null
    Invoke-WebRequest -Uri $ToolsUrl -OutFile (Join-Path $tmp 'tools.zip')
    Expand-Archive -Path (Join-Path $tmp 'tools.zip') -DestinationPath $tmp
    # The zip contains "cmdline-tools/"; sdkmanager expects <sdk>/cmdline-tools/latest/
    New-Item -ItemType Directory -Path (Join-Path $SdkRoot 'cmdline-tools') -Force | Out-Null
    Move-Item -Path (Join-Path $tmp 'cmdline-tools') -Destination (Join-Path $SdkRoot 'cmdline-tools\latest')
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

# --- 3 + 4. Licenses and packages -------------------------------------------------------------
Step 'Accepting Android SDK licenses'
$yes = 1..30 | ForEach-Object { 'y' }
$yes | & $SdkManager "--sdk_root=$SdkRoot" --licenses | Out-Null

Step 'Installing SDK packages (NDK is ~1 GB, this takes a while)'
& $SdkManager "--sdk_root=$SdkRoot" @Packages
if ($LASTEXITCODE -ne 0) { throw "sdkmanager failed with exit code $LASTEXITCODE" }

# --- 5. Environment + local.properties --------------------------------------------------------
Step 'Saving ANDROID_HOME and local.properties'
[Environment]::SetEnvironmentVariable('ANDROID_HOME', $SdkRoot, 'User')
$env:ANDROID_HOME = $SdkRoot
# local.properties is a Java properties file: escape backslashes and the drive colon.
$escaped = $SdkRoot -replace '\\', '\\' -replace ':', '\:'
Set-Content -Path (Join-Path $ProjectRoot 'local.properties') -Value "sdk.dir=$escaped" -Encoding ASCII

$adb = Join-Path $SdkRoot 'platform-tools'
Write-Host "`nDone. SDK: $SdkRoot" -ForegroundColor Green
Write-Host @"

Next (in this same window, or any new terminal):
  .\gradlew.bat :app:fetchLibretroCores      # download the N64/GameCube cores
  .\gradlew.bat :app:installDebug            # build + install on your phone (USB debugging on)

adb lives in $adb
(optional: add it to your PATH to use 'adb logcat -s PartyNightNative')
"@
