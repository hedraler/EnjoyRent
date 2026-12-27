#Requires -Version 5.1
[CmdletBinding()]
param([switch]$WithJava)
$ErrorActionPreference = 'Stop'
$suite = if ($WithJava) { 'topology-java' } else { 'topology' }
& "$PSScriptRoot/EnjoyRent.ps1" Verify -Environment test -Suite $suite
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
