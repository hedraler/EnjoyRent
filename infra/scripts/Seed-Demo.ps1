#Requires -Version 5.1
[CmdletBinding()]
param([switch]$TestDatabase, [string]$BaseUrl)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Common.ps1')
$parameters = @('seed')
if ($TestDatabase) { $parameters += '--test' }
if ($BaseUrl) { $parameters += @('--base-url', $BaseUrl) }
& (Get-DevPython) -X utf8 -B (Join-Path $PSScriptRoot 'database/main.py') @parameters
if ($LASTEXITCODE -ne 0) { throw 'Local demo HTTP setup failed. Run again after resolving the reported problem.' }
