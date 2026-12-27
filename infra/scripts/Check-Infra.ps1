#Requires -Version 5.1
[CmdletBinding()]
param([switch]$IncludeApplications, [switch]$WithTestBackend, [switch]$SkipDatabase,
      [ValidateSet('dev','test')][string]$Environment='dev')
$ErrorActionPreference = 'Stop'
$targets = @($Environment)
if ($WithTestBackend -and $Environment -eq 'dev') { $targets += 'test' }
foreach ($target in $targets) {
    & "$PSScriptRoot/EnjoyRent.ps1" InfraCheck -Environment $target -WithApplications:$IncludeApplications -SkipDatabase:$SkipDatabase
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
