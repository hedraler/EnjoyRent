#Requires -Version 5.1
[CmdletBinding()]
param([switch]$RenewPermit, [ValidateSet('dev','test')][string]$Environment='dev')
$ErrorActionPreference = 'Stop'
if ($RenewPermit) { Write-Host 'Only a verified Redis restart can recover the existing permit automatically.' }
& "$PSScriptRoot/EnjoyRent.ps1" Infra -Environment $Environment
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
