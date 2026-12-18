[CmdletBinding()]
param([switch]$RenewPermit)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
if (-not (Get-Command docker.exe -ErrorAction SilentlyContinue)) { throw 'Install Docker Desktop with the WSL2 Linux container engine.' }
Assert-DevDockerTarget
if (-not (Test-Path -LiteralPath '\\.\pipe\dockerDesktopLinuxEngine')) {
    & docker.exe desktop start --timeout 180
    if ($LASTEXITCODE -ne 0) { throw 'Docker Desktop failed to start.' }
}
$engine = & docker.exe --context desktop-linux info --format '{{.OSType}}'
if ($LASTEXITCODE -ne 0 -or $engine -ne 'linux') { throw 'Docker Desktop Linux engine is not ready.' }
& "$PSScriptRoot/Initialize-DevConfig.ps1"
$cfg = Get-DevConfig
Invoke-DevCompose config --quiet
Invoke-DevCompose up -d --pull missing --wait --wait-timeout 200
$python = Get-DevPython
$grant = @('deploy-local')
if ($RenewPermit) { $grant += '--renew' }
& $python "$PSScriptRoot/Test-SentinelTopology.py" @grant
if ($LASTEXITCODE -ne 0) { throw 'Primary verification failed. Check the three Sentinels and the permit file.' }
& "$PSScriptRoot/Initialize-Topics.ps1"
Write-Host 'Windows development middleware is ready.'
