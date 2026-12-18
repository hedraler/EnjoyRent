[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
Invoke-DevCompose stop --timeout 35
Write-Host 'Stopped enjoy-rent-dev. Containers and all data volumes were retained.'
