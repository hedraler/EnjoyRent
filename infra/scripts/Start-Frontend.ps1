#Requires -Version 5.1
[CmdletBinding()]
param([ValidateSet('user','admin','both')][string]$Client='both', [switch]$Restart, [switch]$TestDatabase)
$ErrorActionPreference = 'Stop'
$target = if ($TestDatabase) { 'test' } else { 'dev' }
$units = @()
if ($Client -in @('both','user')) { $units += 'web' }
if ($Client -in @('both','admin')) { $units += 'admin' }
$action = if ($Restart) { 'UnitRestart' } else { 'UnitStart' }
& "$PSScriptRoot/EnjoyRent.ps1" $action -Unit $units -Environment $target
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
