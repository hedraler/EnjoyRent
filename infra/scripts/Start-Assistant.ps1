#Requires -Version 5.1
[CmdletBinding()]
param([switch]$TestDatabase, [switch]$WithFrontend, [switch]$Restart, [switch]$Stop)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Processes.ps1"
$agentRoot = Join-Path (Split-Path $DevRoot -Parent) 'rent-agent'
$python = Join-Path $agentRoot '.venv/Scripts/python.exe'
$entry = Join-Path $agentRoot 'run_enjoy.py'
$name = if ($TestDatabase) { 'assistant-test' } else { 'assistant' }
$port = if ($TestDatabase) { 18019 } else { 8019 }
$backend = if ($TestDatabase) { 18088 } else { 8088 }
$current = Get-DevProcess $name
if ($current -and ($Restart -or $Stop)) {
    # Windows venv uses a launcher. Confirm the child belongs to the recorded launcher.
    $children = @(Get-CimInstance Win32_Process -Filter "ParentProcessId=$($current.Id)" |
        Where-Object { $_.Name -eq 'python.exe' -and $_.CommandLine.Contains($entry) })
    foreach ($child in $children) { Stop-Process -Id $child.ProcessId -ErrorAction Stop }
    if (-not $current.WaitForExit(3000)) { Stop-DevProcess $name }
    $current = $null
}
if ($Stop) {
    if ($TestDatabase -and $WithFrontend) { Stop-DevProcess 'assistant-user-test' }
    return
}
if (-not (Test-Path -LiteralPath $entry -PathType Leaf) -or
    -not (Test-Path -LiteralPath $python -PathType Leaf)) {
    throw 'Expected ../rent-agent/run_enjoy.py and its Python environment. Run setup.cmd in rent-agent first.'
}
$health = Invoke-RestMethod -Uri "http://127.0.0.1:$backend/actuator/health/infra" -TimeoutSec 8
if (-not (Test-DevBackendHealth $health)) { throw 'Start the matching EnjoyRent backend first.' }
if (-not $current) {
    Assert-DevPortFree $port
    $arguments = @('-X','utf8',('"' + $entry + '"'))
    if ($TestDatabase) { $arguments += '--test' }
    $current = Start-DevProcess $name $python $arguments $agentRoot @{}
}
$url = "http://127.0.0.1:$port/api/agent/v1/health"
Wait-DevService $current $name $url 60
if ((Invoke-RestMethod -Uri $url).mode -ne 'enjoyrent') { throw 'Unexpected assistant source.' }
if ($WithFrontend) {
    & "$PSScriptRoot/Start-Frontend.ps1" -Client user -TestDatabase:$TestDatabase -Restart:$Restart
    if ($TestDatabase) { Write-Host 'EnjoyRent test http://127.0.0.1:5273/find' }
}
