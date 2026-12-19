param(
    [ValidateSet('help','doctor','build','install','launch','logs','test','sender','stream','tone','fallback')]
    [string]$Command = 'help',
    [string]$TV = $env:FIREPLAY_TV,
    [ValidateSet('armeabi-v7a','arm64-v8a')][string]$Abi='armeabi-v7a',
    [ValidateRange(0,100)][int]$Volume=100
)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
function Invoke-FirePlayTool([string]$Executable, [string[]]$Arguments) {
    if (!$Executable) { throw 'Required program missing. Run .\fireplay.ps1 doctor' }
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Executable exited with $LASTEXITCODE" }
}
function Find-FirePlayTool([string[]]$Candidates) {
    foreach ($candidate in $Candidates) {
        if (!$candidate) { continue }
        $item=Get-Command $candidate -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($item) { return $item.Source }
    }
}
if ($Command -eq 'help') {
    Write-Output @'
Set $env:FIREPLAY_TV to the Fire TV IPv4 or supply -TV per command.
  doctor     show paths and prerequisites
  build      debug APK (default armeabi-v7a, or -Abi arm64-v8a)
  install    build, update via ADB and launch
  launch     start installed FirePlay via ADB
  logs       live filtered logcat (Ctrl+C to stop)
  test       run Java protocol and calibration tests
  sender     test and build Rust sender
  stream     start Rust WASAPI loopback, optional -Volume 0..100
  tone       send periodic test tone, optional -Volume 0..100
  fallback   build and run C# sender (native Windows volume)
'@
    return
}
if (!$env:ANDROID_HOME) {
    if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_HOME=$env:ANDROID_SDK_ROOT }
    else { $env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk" }
}
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$jdk=Get-ChildItem "$PSScriptRoot\jdk17" -Filter javac.exe -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
if ($jdk) { $env:JAVA_HOME=$jdk.Directory.Parent.FullName }
if ($env:JAVA_HOME) { $env:Path="$env:JAVA_HOME\bin;$env:Path" }
if (Test-Path '.\.gradle-user-home') { $env:GRADLE_USER_HOME="$PSScriptRoot\.gradle-user-home" }
if (Test-Path '.\.android-user-home') { $env:ANDROID_USER_HOME="$PSScriptRoot\.android-user-home" }
$gradle=Find-FirePlayTool @("$PSScriptRoot\gradlew.bat","$PSScriptRoot\gradle-8.7\bin\gradle.bat",'gradle.bat')
$adb=Find-FirePlayTool @("$env:ANDROID_HOME\platform-tools\adb.exe",'C:\platform-tools\adb.exe','adb.exe')
$cargo=Find-FirePlayTool @('cargo.exe',"$env:USERPROFILE\.cargo\bin\cargo.exe")
$crypto="third_party\android_openssl\ssl_3\$Abi\libcrypto.a"
$rust="$PSScriptRoot\pc-audio\rust-sender"
$exe="$rust\target\release\fireplay-pc-sender.exe"
if ($Command -eq 'doctor') {
    [pscustomobject]@{ JavaHome=$env:JAVA_HOME; SDK=$env:ANDROID_HOME; Gradle=$gradle; ADB=$adb; Cargo=$cargo;
        Platform34=(Test-Path "$env:ANDROID_HOME\platforms\android-34\android.jar");
        NDK=(Test-Path "$env:ANDROID_HOME\ndk\27.3.13750724"); CMake=(Test-Path "$env:ANDROID_HOME\cmake\3.22.1");
        ABI=$Abi; Libcrypto=(Test-Path $crypto); TV=$TV } | Format-List
    return
}
if ($Command -in @('install','launch','logs','stream','tone','fallback')) {
    $address=$null
    if (!$TV -or ![System.Net.IPAddress]::TryParse($TV,[ref]$address) -or $address.AddressFamily -ne 'InterNetwork') {
        throw 'Provide -TV with a Fire TV IPv4 address, without a port.'
    }
}
if ($Command -eq 'test') {
    & "$PSScriptRoot\pc-audio\tests\Test-Protocol.ps1"
    return
}
if ($Command -in @('build','install')) {
    if (!(Test-Path $crypto)) { throw "Missing $crypto. See README OpenSSL setup." }
    Invoke-FirePlayTool $gradle @(':app:assembleDebug',"-PfireplayAbi=$Abi",'--no-daemon','--stacktrace')
    if ($Command -eq 'build') { return }
}
if ($Command -in @('install','launch','logs')) {
    $device="${TV}:5555"
    Invoke-FirePlayTool $adb @('connect',$device)
    Invoke-FirePlayTool $adb @('-s',$device,'get-state')
    if ($Command -eq 'logs') {
        Invoke-FirePlayTool $adb @('-s',$device,'logcat','-s','FirePlay','FirePlay-jni','FirePlay-audio','AudioTrack','AndroidRuntime')
        return
    }
    if ($Command -eq 'install') {
        Invoke-FirePlayTool $adb @('-s',$device,'install','-r','app\build\outputs\apk\debug\app-debug.apk')
    }
    Invoke-FirePlayTool $adb @('-s',$device,'shell','am','start','-n','org.fireplay/.MainActivity')
    return
}
if ($Command -eq 'fallback') {
    & "$PSScriptRoot\pc-audio\windows\Build-Sender.ps1"
    Invoke-FirePlayTool "$PSScriptRoot\pc-audio\windows\PentaAudioSender.exe" @($TV,'5055')
    return
}
Push-Location $rust
try {
    if ($Command -eq 'sender') { Invoke-FirePlayTool $cargo @('test','--release') }
    Invoke-FirePlayTool $cargo @('build','--release','--target-dir',"$rust\target")
    if ($Command -ne 'sender') {
        $options=@($TV,'5055','--volume',"$Volume")
        if ($Command -eq 'tone') { $options+='--tone' }
        Invoke-FirePlayTool $exe $options
    }
} finally { Pop-Location }
