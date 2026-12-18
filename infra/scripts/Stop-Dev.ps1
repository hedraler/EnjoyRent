[CmdletBinding()]
param([switch]$KeepInfra, [switch]$OnlyTest)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Processes.ps1"
if (-not $OnlyTest -and -not $KeepInfra) { Assert-DevDockerTarget }
& "$PSScriptRoot/Start-Assistant.ps1" -TestDatabase -WithFrontend -Stop
Stop-DevProcess 'backend-test'
if ($OnlyTest) { return }
& "$PSScriptRoot/Start-Assistant.ps1" -Stop
foreach ($service in 'admin','user','backend') { Stop-DevProcess $service }
if (-not $KeepInfra) { & "$PSScriptRoot/Stop-Infra.ps1" }
