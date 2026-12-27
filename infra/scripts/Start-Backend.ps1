#Requires -Version 5.1
[CmdletBinding()]
param([switch]$SkipBuild, [switch]$TestDatabase, [switch]$Restart,
      [ValidateSet('local','smtp')][string]$MailMode='local')
$ErrorActionPreference = 'Stop'
$target = if ($TestDatabase) { 'test' } else { 'dev' }
& "$PSScriptRoot/EnjoyRent.ps1" Backend -Environment $target -MailMode $MailMode -Restart:$Restart -SkipBuild:$SkipBuild
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
