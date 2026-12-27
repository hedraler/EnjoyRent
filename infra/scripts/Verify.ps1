#Requires -Version 5.1
[CmdletBinding()]
param([switch]$IncludeDatabase, [switch]$WithBrowser, [switch]$WithLive,
      [ValidateSet('All','Backend','Frontend')][string]$Stage = 'All',
      [ValidateSet('dev','test')][string]$Environment = 'test')
$ErrorActionPreference = 'Stop'
if ($WithLive -and $Stage -ne 'All') { throw '-WithLive requires -Stage All.' }
if ($WithLive -and $Environment -ne 'test') { throw 'Live browser journeys require the isolated test stack.' }
if ($WithBrowser -and $Stage -eq 'Backend') { throw '-WithBrowser requires a frontend stage.' }
$suites = @()
if ($Stage -ne 'Frontend') {
    $suites += @('java','legacy','storage','offline','agent')
    if ($IncludeDatabase -or $WithLive) { $suites += @('database','agentmysql') }
}
if ($Stage -ne 'Backend') {
    if ($WithBrowser) { $suites += 'browser' } else { $suites += 'frontend' }
}
if ($WithLive) { $suites += @('live','journeys') }
& "$PSScriptRoot/EnjoyRent.ps1" Verify -Environment $Environment -Suite $suites
