[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
Assert-DevDockerTarget
[void][IO.Directory]::CreateDirectory($DevState)

function New-LocalSecret([int]$Size = 24) {
    $bytes = New-Object byte[] $Size
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return [BitConverter]::ToString($bytes).Replace('-','').ToLowerInvariant()
}

$example = Join-Path $DevRoot '.env.example'
$cfg = if (Test-Path -LiteralPath $DevEnv) { Get-DevConfig } else { @{} }
$defaults = Get-DevConfig $example
$secrets = @('MYSQL_ROOT_PASSWORD','MYSQL_PASSWORD','MYSQL_TEST_PASSWORD','REDIS_PASSWORD','DEMO_PASSWORD')
$updated = $false
$lines = [Collections.Generic.List[string]]::new()
if (Test-Path -LiteralPath $DevEnv) { $lines.AddRange([IO.File]::ReadAllLines($DevEnv)) }
$missing = @($secrets | Where-Object { -not $cfg[$_] })
if ($missing.Count -gt 0) {
    $volumes = & docker.exe --context desktop-linux volume ls --filter 'label=com.docker.compose.project=enjoy-rent-dev' --format '{{.Name}}'
    if ($LASTEXITCODE -ne 0) { throw 'Cannot verify existing development volumes.' }
    if ($volumes) { throw 'Existing local volumes found. Restore the matching .env first. No keys changed.' }
}
foreach ($key in $defaults.Keys) {
    if ($cfg.ContainsKey($key) -and $missing -notcontains $key) { continue }
    $val = $defaults[$key]
    if ($missing -contains $key) {
        $val = if ($key -eq 'DEMO_PASSWORD') { 'D3' + (New-LocalSecret 11) } else { New-LocalSecret }
    }
    if ($cfg.ContainsKey($key)) {
        for ($i = 0; $i -lt $lines.Count; $i++) {
            if ($lines[$i] -match "^\s*$key\s*=") { $lines[$i] = "$key=$val" }
        }
    } else { $lines.Add("$key=$val") }
    $updated = $true
}
if ($updated) {
    $tmp = Join-Path $DevState ("env-" + [guid]::NewGuid().ToString('N'))
    [IO.File]::WriteAllLines($tmp,$lines,[Text.UTF8Encoding]::new($false))
    if (Test-Path -LiteralPath $DevEnv) {
        [IO.File]::Replace($tmp,$DevEnv,($tmp + '.bak'))
    } else { [IO.File]::Move($tmp,$DevEnv) }
}
$cfg = Get-DevConfig
if ($cfg.REDIS_SENTINEL_NODES -ne $defaults.REDIS_SENTINEL_NODES -or
    $cfg.CACHE_MASTER_PERMIT_FILE -ne $defaults.CACHE_MASTER_PERMIT_FILE -or
    $cfg.ROCKETMQ_NAMESRV -ne $defaults.ROCKETMQ_NAMESRV) {
    throw 'Use the local Sentinel, permit and NameServer values in .env.example. Do not reuse a different deployment permit.'
}
if ($cfg.REDIS_PASSWORD -notmatch '^[a-zA-Z0-9_-]{24,128}$') { throw 'Use a URL-safe local Redis password of 24-128 characters.' }
foreach ($key in 'MYSQL_PORT','REDIS_TEST_PORT') {
    if ($cfg[$key] -notmatch '^\d{4,5}$' -or [int]$cfg[$key] -gt 65535) { throw "Invalid port in $key" }
}
foreach ($key in $defaults.Keys) {
    if ($null -ne [Environment]::GetEnvironmentVariable($key,'Process') -and
        [Environment]::GetEnvironmentVariable($key,'Process') -cne $cfg[$key]) {
        Write-Verbose "The project .env takes precedence over inherited $key for local services."
    }
}
$python = Get-DevPython
& $python -c "import importlib.util as u,sys;sys.exit(0 if all(u.find_spec(x) for x in ('pymysql','bcrypt','cryptography','dotenv')) else 1)"
if ($LASTEXITCODE -ne 0) {
    $venv = Join-Path $DevState 'python'
    if (-not (Test-Path -LiteralPath "$venv/Scripts/python.exe")) {
        & $python -m venv $venv
        if ($LASTEXITCODE -ne 0) { throw 'Cannot create a local Python virtual environment.' }
    }
    & "$venv/Scripts/python.exe" -m pip install --disable-pip-version-check -r "$PSScriptRoot/requirements-dev.txt"
    if ($LASTEXITCODE -ne 0) { throw 'Failed to install development helpers.' }
    $env:ENJOY_PYTHON = "$venv/Scripts/python.exe"
}
Write-Host 'Local configuration verified.'
