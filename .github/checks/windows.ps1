# windows.ps1 <setup.exe>: installs HQGram silently into an empty folder, starts it, closes and removes it.
param([Parameter(Mandatory)][string]$Setup)
$ErrorActionPreference = 'Stop'
$app = Join-Path $env:RUNNER_TEMP 'hqgram-app'
$data = Join-Path $env:RUNNER_TEMP 'hqgram-data'
$null = New-Item -ItemType Directory $data
$p = Start-Process $Setup -PassThru -Wait -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/DIR=`"$app`""
if ($p.ExitCode) { throw "The installer ended with $($p.ExitCode)" }
$exe = Join-Path $app 'HQGram.exe'
"installed $((Get-Item $exe).VersionInfo.ProductVersion)"
$p = Start-Process $exe -PassThru -ArgumentList '-many', '-workdir', "`"$data`""
for ($i = 0; $i -lt 120 -and !$p.HasExited -and $p.MainWindowHandle -eq 0; $i++) { Start-Sleep -Milliseconds 500; $p.Refresh() }
if (!$p.HasExited) { Start-Sleep 10; $p.Refresh() }
if ($p.HasExited) {
  Get-Content (Join-Path $data 'log.txt') -ErrorAction SilentlyContinue | Select-Object -Last 20
  throw "The program has closed with $($p.ExitCode)"
}
if ($p.MainWindowHandle -eq 0) { throw 'No window' }
"started, window '$($p.MainWindowTitle)', responding $($p.Responding), memory $([int]($p.WorkingSet64 / 1MB)) MB"
if (!$p.Responding) { throw 'The program does not respond' }
Start-Process $exe -Wait -ArgumentList '-many', '-workdir', "`"$data`"", '-quit'
if (!$p.WaitForExit(20000)) { $p.Kill(); $p.WaitForExit(); 'closed by force' } else { 'closed' }
$remove = Get-ChildItem $app -Filter 'unins*.exe' | Select-Object -First 1
if (!$remove) { throw 'No uninstaller' }
Start-Process $remove.FullName -Wait -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART'
for ($i = 0; $i -lt 40 -and (Test-Path $exe); $i++) { Start-Sleep -Milliseconds 500 }
if (Test-Path $exe) { throw 'The program was not removed' }
'removed, all good'
