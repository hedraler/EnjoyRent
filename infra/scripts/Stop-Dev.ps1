#Requires -Version 5.1
[CmdletBinding()]
param([switch]$KeepInfra, [switch]$OnlyTest, [ValidateSet('dev','test','both')][string]$Environment = 'both')
$ErrorActionPreference = 'Stop'
if ($OnlyTest) { $Environment = 'test' }
if ($Environment -in @('test','both')) {
    & "$PSScriptRoot/EnjoyRent.ps1" Stop -Environment test -KeepInfra:($KeepInfra -or $OnlyTest -or $Environment -eq 'both')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
if ($Environment -in @('dev','both')) {
    & "$PSScriptRoot/EnjoyRent.ps1" Stop -Environment dev -KeepInfra:$KeepInfra
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
