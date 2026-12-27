#Requires -Version 5.1
# Retain the former flags. Namespace operations always use the validated local Broker API.
[CmdletBinding()]
param([switch]$WithHttp, [switch]$UseBrokerApi)
$ErrorActionPreference = 'Stop'
$suite = if ($WithHttp) { 'booking-http' } else { 'booking-mq' }
& "$PSScriptRoot/EnjoyRent.ps1" Verify -Environment test -Suite $suite
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
