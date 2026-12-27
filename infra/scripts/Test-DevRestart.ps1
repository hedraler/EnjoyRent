#Requires -Version 5.1
# Only er-ms-261218. No deletion of volumes, databases or local configuration.
[CmdletBinding()]
param([switch]$SkipBuild, [ValidateSet('dev','test')][string]$Environment = 'dev')
$ErrorActionPreference = 'Stop'
if (-not $SkipBuild) {
    & "$PSScriptRoot/EnjoyRent.ps1" Start -Environment $Environment
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
& "$PSScriptRoot/EnjoyRent.ps1" ColdCheck -Environment $Environment
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
