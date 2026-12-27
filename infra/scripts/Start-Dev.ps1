#Requires -Version 5.1
[CmdletBinding()]
param([switch]$SkipBuild, [switch]$Restart, [switch]$WithTestBackend, [switch]$RenewPermit,
      [switch]$WithAssistant, [ValidateSet('dev','test')][string]$Environment = 'dev',
      [ValidateSet('local','smtp')][string]$MailMode = 'local')
$ErrorActionPreference = 'Stop'
# Assistant and a checked Redis recovery permit are part of each release.
# A deliberate failover still requires explicit verification of the new generation.
if ($RenewPermit) { Write-Host 'Only a verified Redis restart can recover the existing permit automatically.' }
if ($WithAssistant) { Write-Host 'The platform Agent is included.' }
$action = if ($Restart) { 'Restart' } else { 'Start' }
& "$PSScriptRoot/EnjoyRent.ps1" $action -Environment $Environment -MailMode $MailMode -SkipBuild:$SkipBuild
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
if ($WithTestBackend -and $Environment -eq 'dev') {
    & "$PSScriptRoot/EnjoyRent.ps1" $action -Environment test -SkipBuild
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
