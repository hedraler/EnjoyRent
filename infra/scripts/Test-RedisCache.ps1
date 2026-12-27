#Requires -Version 5.1
# The HTTP tests own a short-lived Redis instance or a separate six-node simulation.
[CmdletBinding(DefaultParameterSetName='Standalone')]
param(
    [Parameter(ParameterSetName='Standalone')][switch]$WithSentinelLock,
    [Parameter(Mandatory,ParameterSetName='Lock')][switch]$SentinelLockOnly,
    [Parameter(Mandatory,ParameterSetName='Http')][switch]$SentinelHttpOnly,
    [Parameter(Mandatory,ParameterSetName='Payment')][switch]$SentinelPaymentOnly
)
$ErrorActionPreference = 'Stop'
$suites = @()
if ($PSCmdlet.ParameterSetName -eq 'Standalone') { $suites += 'cache' }
if ($WithSentinelLock -or $SentinelLockOnly) { $suites += 'cache-lock' }
if ($SentinelHttpOnly) { $suites += 'cache-http' }
if ($SentinelPaymentOnly) { $suites += 'cache-payment' }
& "$PSScriptRoot/EnjoyRent.ps1" Verify -Environment test -Suite $suites
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
