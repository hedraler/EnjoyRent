#Requires -Version 5.1
[CmdletBinding()]
param([switch]$TestDatabase)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Common.ps1')
$parameters = @('check')
if ($TestDatabase) { $parameters += '--test' }
& (Get-DevPython) -X utf8 -B (Join-Path $PSScriptRoot 'database/main.py') @parameters
if ($LASTEXITCODE -ne 0) { throw 'Local database checks failed.' }
