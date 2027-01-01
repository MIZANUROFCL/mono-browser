# Installs the setup file, looks whether Windows knows Mono as a browser, opens it with an address, and takes it off again.
param([string]$setup, [string]$shots)
$ErrorActionPreference = 'Stop'
function Check($ok, $name) { if ($ok) { "right: $name" } else { "FAILED: $name"; $script:bad = 1 } }
$bad = 0
Start-Process $setup '/S' -Wait
$dir = "$env:LOCALAPPDATA\Programs\mono-browser"; $exe = "$dir\Mono.exe"
Check (Test-Path $exe) 'installed'
Check ((Get-ItemProperty 'HKCU:\Software\RegisteredApplications').Mono) 'registered as a browser'
Check ((Get-ItemProperty 'HKCU:\Software\Classes\MonoHTML\shell\open\command').'(default)' -like "*$exe*") 'opens links'
$t = Get-Date
Start-Process $exe 'https://example.com/', '--remote-debugging-port=9444'
$pages = $null
foreach ($n in 1..60) { Start-Sleep -Milliseconds 500; try { $pages = Invoke-RestMethod http://127.0.0.1:9444/json/list; if ($pages.title -contains 'Example Domain') { break } } catch {} }
"seconds until the page: " + [math]::Round(((Get-Date) - $t).TotalSeconds, 1)
Check ($pages.url -like '*ui/index.html*') 'the window is there'
Check ($pages.title -contains 'Example Domain') 'a page loads over HTTPS'
Start-Sleep 2
New-Item -ItemType Directory -Force $shots | Out-Null
& "$PSScriptRoot\shot.ps1" "$shots\installed.png"
$p = Get-Process Mono
"processes: $($p.Count), memory: $([math]::Round(($p | Measure-Object PrivateMemorySize64 -Sum).Sum / 1MB)) MB"
$p | Where-Object { $_.MainWindowHandle -ne 0 } | ForEach-Object { $_.CloseMainWindow() | Out-Null }
Start-Sleep 4
Check (-not (Get-Process Mono -ErrorAction SilentlyContinue)) 'closes'
# There is no Windows Hello here: what counts is that Windows answers (1 is "no such device"), with a window and without.
$able = & "$dir\resources\vpn\monovpn.exe" hello able | Out-String; $ask = & "$dir\resources\vpn\monovpn.exe" hello ask 0 | Out-String
"Windows Hello: $($able.Trim()) / $($ask.Trim())"
Check ($able -match '^(yes 0|none [1-4])') 'Windows Hello can be looked for'
Check ($ask -match '^\w+ [0-6]') 'and asked'
Start-Process "$dir\Uninstall Mono.exe" '/S' -Wait; Start-Sleep 5
Check (-not (Test-Path $exe)) 'taken off'
Check (-not (Test-Path 'HKCU:\Software\Clients\StartMenuInternet\Mono')) 'no longer a browser'
exit $bad
