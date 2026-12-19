param([string]$JavaHome = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
if (!$JavaHome) { $JavaHome = 'C:\android\jdk\jdk-17.0.14+7' }
if (!(Test-Path (Join-Path $JavaHome 'bin\javac.exe'))) {
    $JavaHome = 'C:\Program Files\Android\Android Studio\jbr'
}
$javac = Join-Path $JavaHome 'bin\javac.exe'
$java = Join-Path $JavaHome 'bin\java.exe'
if (!(Test-Path $javac)) { throw "Missing full JDK: $JavaHome" }
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$src = Join-Path $repo 'app\src\main\java\org\fireplay\pcaudio'
$out = Join-Path $PSScriptRoot 'out'
New-Item $out -ItemType Directory -Force | Out-Null
& $javac -encoding UTF-8 -source 8 -target 8 -d $out (Join-Path $src 'Calibration.java') (Join-Path $src 'Packet.java') (Join-Path $src 'JitterBuffer.java') (Join-Path $PSScriptRoot 'ProtocolTest.java') (Join-Path $PSScriptRoot 'CalibrationTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Protocol test compilation failed.' }
& $java -cp $out org.fireplay.pcaudio.ProtocolTest
if ($LASTEXITCODE -ne 0) { throw 'Protocol test failed.' }
& $java -cp $out org.fireplay.pcaudio.CalibrationTest
if ($LASTEXITCODE -ne 0) { throw 'Calibration test failed.' }
