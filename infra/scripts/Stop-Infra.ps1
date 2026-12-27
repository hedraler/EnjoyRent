#Requires -Version 5.1
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
# The new command refuses to stop middleware while the managed applications are running.
& "$PSScriptRoot/EnjoyRent.ps1" InfraStop
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
