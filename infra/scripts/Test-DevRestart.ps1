#Requires -Version 5.1
# Quiescent local acceptance run. Never remove a project volume or touch another project's service.
[CmdletBinding()]
param([switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Processes.ps1"
$run = 'restart-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff')
$folder = Join-Path $DevState $run
[void][IO.Directory]::CreateDirectory($folder)
$python = Get-DevPython
function Invoke-RestartCheck([string]$Mode) {
    & $python -X utf8 -B "$PSScriptRoot/database/restart_check.py" $Mode $run
    if ($LASTEXITCODE -ne 0) { throw "Restart $Mode comparison failed. See $folder" }
}
function Get-DevMountNames {
    $names = & docker.exe --context desktop-linux volume ls --filter 'label=com.docker.compose.project=enjoy-rent-dev' --format '{{.Name}}'
    if ($LASTEXITCODE -ne 0 -or @($names).Count -lt 9) { throw 'Required project volumes were not found.' }
    return @($names | Sort-Object)
}
Push-Location -LiteralPath $DevRoot
try {
    Write-Host "Local restart checks: $folder"
    & "$PSScriptRoot/Check-Infra.ps1" -IncludeApplications -WithTestBackend
    $volumes = @(Get-DevMountNames)
    foreach ($name in 'admin','user','backend','backend-test') {
        if (-not (Get-DevProcess $name)) { throw "Start-Dev.ps1 -WithTestBackend must own $name before this test." }
    }
    $stopped = $false
    try {
        Invoke-RestartCheck 'before'
        $stopped = $true
        & "$PSScriptRoot/Stop-Dev.ps1"
        if (@(Invoke-DevCompose ps --status running -q).Count) { throw 'Project containers still running after stop.' }
        foreach ($port in 5173,5174,8088,18088) { Assert-DevPortFree $port }
        if (Compare-Object $volumes @(Get-DevMountNames)) { throw 'Project volume names changed during stop.' }
        Write-Host 'Stopped all project applications and containers. All project volumes remain.'
    } finally {
        if ($stopped) { & "$PSScriptRoot/Start-Dev.ps1" -WithTestBackend -SkipBuild:$SkipBuild }
    }
    if (Compare-Object $volumes @(Get-DevMountNames)) { throw 'Volume names changed during startup.' }
    Invoke-RestartCheck 'after'
    & "$PSScriptRoot/Start-Dev.ps1" -WithTestBackend -SkipBuild
    Invoke-RestartCheck 'application'
    Write-Host "Local restart and idempotent start verified. Project volumes=$($volumes.Count)"
} finally { Pop-Location }
