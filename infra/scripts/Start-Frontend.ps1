[CmdletBinding()]
param([ValidateSet('user','admin','both')][string]$Client = 'both', [switch]$Restart,
      [switch]$TestDatabase)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Processes.ps1"
if ($TestDatabase -and $Client -ne 'user') { throw 'Test frontend requires -Client user.' }
$node = Get-Command node.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1 -ExpandProperty Source
if ([version](& $node -p 'process.versions.node') -lt [version]'22.18.0') { throw 'Node.js 22.18.0 or later is required.' }
foreach ($name in @('user','admin')) {
    if ($Client -ne 'both' -and $Client -ne $name) { continue }
    $dir = Join-Path $DevRoot "frontend-$name"
    $entry = Join-Path $dir 'node_modules/vite/bin/vite.js'
    $port = if ($TestDatabase) { 5273 } elseif ($name -eq 'user') { 5173 } else { 5174 }
    $service = if ($TestDatabase) { 'assistant-user-test' } else { $name }
    $backend = if ($TestDatabase) { '18088' } else { '8088' }
    $current = Get-DevProcess $service
    if ($current -and $Restart) { Stop-DevProcess $service; $current = $null }
    if (-not $current) {
        Assert-DevPortFree $port
        if (-not (Test-Path -LiteralPath $entry) -or
            ($name -eq 'user' -and -not (Test-Path -LiteralPath (Join-Path $dir 'node_modules/lucide-vue-next/package.json')))) {
            Push-Location -LiteralPath $dir
            try {
                $installArgs = Get-DevNpmInstallArguments
                & npm.cmd @installArgs
                if ($LASTEXITCODE -ne 0) { throw "Frontend dependency installation failed for $name" }
            } finally { Pop-Location }
        }
        $current = Start-DevProcess $service $node @(('"' + $entry + '"'),'--host','127.0.0.1','--port',"$port",'--strictPort') $dir @{ENJOY_BACKEND_PORT=$backend}
    }
    Wait-DevService $current $service "http://127.0.0.1:$port/" 45
}
