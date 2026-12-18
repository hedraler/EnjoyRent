[CmdletBinding()]
param([switch]$SkipBuild, [switch]$Restart, [switch]$WithTestBackend, [switch]$RenewPermit,
      [switch]$WithAssistant)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
Push-Location -LiteralPath $DevRoot
try {
    & "$PSScriptRoot/Start-Infra.ps1" -RenewPermit:$RenewPermit
    & "$PSScriptRoot/Init-Database.ps1"
    & "$PSScriptRoot/Start-Backend.ps1" -SkipBuild:$SkipBuild -Restart:$Restart
    & "$PSScriptRoot/Seed-Demo.ps1"
    & "$PSScriptRoot/Start-Frontend.ps1" -Restart:$Restart
    if ($WithAssistant) { & "$PSScriptRoot/Start-Assistant.ps1" -Restart:$Restart }
    if ($WithTestBackend) {
        & "$PSScriptRoot/Init-Database.ps1" -TestDatabase
        & "$PSScriptRoot/Initialize-Topics.ps1" -TestDatabase
        & "$PSScriptRoot/Start-Backend.ps1" -SkipBuild -TestDatabase -Restart:$Restart
        & "$PSScriptRoot/Seed-Demo.ps1" -TestDatabase -BaseUrl 'http://127.0.0.1:18088'
        if ($WithAssistant) {
            & "$PSScriptRoot/Start-Assistant.ps1" -TestDatabase -WithFrontend -Restart:$Restart
        }
    }
    & "$PSScriptRoot/Check-Infra.ps1" -IncludeApplications -WithTestBackend:$WithTestBackend
    Write-Host 'User http://127.0.0.1:5173/    Admin http://127.0.0.1:5174/    Dashboard http://127.0.0.1:8082/'
} finally { Pop-Location }
