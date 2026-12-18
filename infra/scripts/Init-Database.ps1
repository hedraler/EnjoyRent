#Requires -Version 5.1
[CmdletBinding()]
param([switch]$TestDatabase, [switch]$NoDemo)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Common.ps1')
$parameters = @('init')
if ($TestDatabase) { $parameters += '--test' }
if ($NoDemo) { $parameters += '--no-demo' }
& (Get-DevPython) -X utf8 -B (Join-Path $PSScriptRoot 'database/main.py') @parameters
if ($LASTEXITCODE -ne 0) { throw 'Local MySQL initialization failed. Existing data was not reset.' }
