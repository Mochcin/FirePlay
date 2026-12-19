$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
# .NET Framework 4.x ships a C# compiler with Windows 10/11.
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (!(Test-Path $csc)) { $csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe' }
if (!(Test-Path $csc)) { throw 'Brak kompilatora .NET Framework 4.x (csc.exe).' }
$source = Join-Path $PSScriptRoot 'PentaAudioSender.cs'
$out = Join-Path $PSScriptRoot 'PentaAudioSender.exe'
& $csc /nologo /target:exe /optimize+ /platform:anycpu "/out:$out" $source
if ($LASTEXITCODE -ne 0 -or !(Test-Path $out)) { throw 'Kompilacja nadajnika nieudana.' }
Write-Host "Gotowe: $out" -ForegroundColor Green
