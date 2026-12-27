#Requires -Version 5.1
# Restart only the verified er-ms-261218 broker. Requires the selected deployment to be running alone.
[CmdletBinding()]
param([ValidateSet('dev','test')][string]$Environment='dev')
$ErrorActionPreference = 'Stop'
& "$PSScriptRoot/EnjoyRent.ps1" Verify -Environment $Environment -Suite broker
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
