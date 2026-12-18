#Requires -Version 5.1
[CmdletBinding()]
param([Parameter(Mandatory)][string]$BackupPath)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Common.ps1')
$backup = (Resolve-Path -LiteralPath $BackupPath -ErrorAction Stop).ProviderPath
& (Get-DevPython) -X utf8 -B (Join-Path $PSScriptRoot 'database/main.py') restore --backup $backup
if ($LASTEXITCODE -ne 0) { throw 'Restore to a new isolated schema failed. No existing database was replaced.' }
