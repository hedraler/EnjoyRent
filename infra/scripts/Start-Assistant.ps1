#Requires -Version 5.1
[CmdletBinding()]
param([switch]$TestDatabase, [switch]$WithFrontend, [switch]$Restart, [switch]$Stop, [switch]$Status)
$ErrorActionPreference = 'Stop'
$workspace = Split-Path (Split-Path (Split-Path $PSScriptRoot -Parent) -Parent) -Parent
$root = Join-Path $workspace 'rent-agent'
$python = Join-Path $root '.venv/Scripts/python.exe'
$entry = Join-Path $root 'run_enjoy.py'
if (-not (Test-Path -LiteralPath $entry -PathType Leaf) -or
    -not (Test-Path -LiteralPath $python -PathType Leaf)) {
    throw 'Expected ../rent-agent/run_enjoy.py and its Python environment. Run setup.cmd --vectors first.'
}
$arguments = @('-B','-X','utf8',$entry)
if ($TestDatabase) { $arguments += '--test' }
if ($WithFrontend) { $arguments += '--with-frontend' }
if ($Stop) { $arguments += '--stop' }
elseif ($Status) { $arguments += '--status' }
elseif ($Restart) { $arguments += '--restart' }
& $python @arguments
if ($LASTEXITCODE) { throw "Agent operation failed ($LASTEXITCODE)" }
