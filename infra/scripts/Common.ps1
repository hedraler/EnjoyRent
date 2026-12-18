# Shared local helpers. Dot-sourcing this file does not change the host environment.
$DevRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$DevState = Join-Path $DevRoot '.local/windows-dev'
$DevEnv = Join-Path $DevRoot '.env'
$script:DevDockerReadUntil = [datetime]::MinValue

function Get-DevNpmInstallArguments {
    # An npm cache under Program Files or a managed Node installation may be read-only.
    # Keep the path as a separate argument so spaces in the checkout are preserved.
    return @('ci','--include=dev','--no-audit','--no-fund','--cache',(Join-Path $DevState 'npm-cache'))
}

function Test-DevBackendHealth($Health) {
    # A connected Redis server does not mean the running JVM still accepts this recovery grant.
    return ($Health.status -eq 'UP' -and $Health.components.db.status -eq 'UP' -and
        $Health.components.redis.status -eq 'UP' -and $Health.components.cachePermit.status -eq 'UP')
}

function Get-DevConfig([string]$Path = $DevEnv) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "Missing $Path. Run Start-Infra.ps1 first." }
    $settings = @{}
    foreach ($line in [IO.File]::ReadAllLines($Path,[Text.Encoding]::UTF8)) {
        if ($line -match '^\s*(#|$)') { continue }
        if ($line -notmatch '^\s*([A-Za-z_][A-Za-z_0-9]*)\s*=(.*)$') { throw 'Invalid .env entry. Use KEY=VALUE.' }
        $name = $Matches[1]
        $value = $Matches[2].Trim()
        if ($value -match '^"(.*)"$' -or $value -match "^'(.*)'$") { $value = $Matches[1] }
        if ($settings.ContainsKey($name)) { throw "Duplicate .env entry $name" }
        $settings[$name] = $value
    }
    return $settings
}

function Get-DevPython {
    $candidates = @($env:ENJOY_PYTHON, (Join-Path $DevState 'python/Scripts/python.exe'),
        (Join-Path $env:USERPROFILE 'AppData/Local/Programs/Python/Python311/python.exe'))
    if (Get-Command py.exe -ErrorAction SilentlyContinue) {
        $candidates += (& py.exe -3.11 -c 'import sys;print(sys.executable)' 2>$null)
    }
    $candidates += (Get-Command python.exe -ErrorAction SilentlyContinue).Source
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate -PathType Leaf)) {
            return [IO.Path]::GetFullPath($candidate)
        }
    }
    throw 'Python 3.11+ not found. Set ENJOY_PYTHON to python.exe.'
}

function Use-DevJava {
    $candidates = @($env:ENJOY_JAVA_HOME, $env:JAVA_HOME)
    foreach ($folder in @('D:/JDK', "$env:ProgramFiles/Java", "$env:ProgramFiles/Microsoft", "$env:ProgramFiles/Eclipse Adoptium")) {
        if (Test-Path -LiteralPath $folder) {
            $candidates += (Get-ChildItem -LiteralPath $folder -Directory -Filter '*21*').FullName
        }
    }
    foreach ($homePath in $candidates) {
        if ($homePath -and (Test-Path -LiteralPath "$homePath/bin/javac.exe") -and (Test-Path -LiteralPath "$homePath/release") -and
                (Select-String -LiteralPath "$homePath/release" -Pattern '^JAVA_VERSION="21[."]' -Quiet)) {
            $env:JAVA_HOME = [IO.Path]::GetFullPath($homePath)
            if (-not $env:Path.StartsWith("$env:JAVA_HOME\bin;")) { $env:Path = "$env:JAVA_HOME\bin;$env:Path" }
            # The local JVM may otherwise use the Windows console code page for compiler diagnostics.
            foreach ($option in '-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8') {
                $prefix = $option.Split('=')[0] + '='
                if ("$env:MAVEN_OPTS" -notlike "*$prefix*") { $env:MAVEN_OPTS = ("$env:MAVEN_OPTS $option").Trim() }
            }
            return
        }
    }
    throw 'JDK 21 not found. Set ENJOY_JAVA_HOME or JAVA_HOME to the JDK 21 directory.'
}

# A context name alone does not prove that its endpoint is this Windows machine.
function Assert-DevDockerTarget {
    $script:DevDockerReadUntil = [datetime]::MinValue
    $endpoint = @(& docker.exe context inspect desktop-linux --format '{{.Endpoints.docker.Host}}' 2>$null)
    if ($LASTEXITCODE -ne 0 -or $endpoint.Count -ne 1 -or
        $endpoint[0] -cne 'npipe:////./pipe/dockerDesktopLinuxEngine') {
        throw 'Expected the Windows Docker Desktop Linux engine pipe. No Docker operation was issued.'
    }
    $script:DevDockerReadUntil = [datetime]::UtcNow.AddSeconds(30)
}

function Set-DevProcessVariable($Key, $Value) {
    # PowerShell 7.5 converts a null argument to an empty string, which overrides Spring's defaults.
    if ($null -eq $Value) {
        [Environment]::SetEnvironmentVariable($Key,[NullString]::Value,'Process')
    } else { [Environment]::SetEnvironmentVariable($Key,$Value,'Process') }
}

function Invoke-DevCompose {
    # Build the prefix here so a caller cannot redirect a later stop by editing a shared argument list.
    $DevCompose = @('--context','desktop-linux','compose','--env-file',$DevEnv,'-p','enjoy-rent-dev',
        '-f',(Join-Path $DevRoot 'infra/compose.yml'),'-f',(Join-Path $DevRoot 'infra/compose.redis-sentinel.yml'))
    $options = $args
    if ($args[0] -ceq 'exec' -and $args[1] -ceq '-T' -and $args[2] -cmatch '^[a-z][a-z0-9-]*$') {
        # Options after the service belong to the container command, e.g. redis-cli -p.
        $options = $args[0..2]
    }
    if ($args[0] -cnotmatch '^[a-z][a-z0-9-]*$' -or
        ($options -cmatch '^(-p|--(project-name|project-directory|context|file|env-file)(=|$))')) {
        throw 'Only the fixed enjoy-rent-dev project is supported.'
    }
    # Recheck before each mutation. Repeated status and offset polls can share a recent inspection.
    $poll = $args[0] -cin @('ps','logs','config') -or
        ($args[0] -ceq 'exec' -and $args[1] -ceq '-T' -and $args[2] -ceq 'broker' -and $args[3] -ceq 'cat')
    if (-not $poll -or [datetime]::UtcNow -ge $script:DevDockerReadUntil) { Assert-DevDockerTarget }
    # Compose otherwise lets inherited values silently override --env-file.
    $inherited = @{}
    try {
        foreach ($key in 'MYSQL_DATABASE','MYSQL_USER','MYSQL_PASSWORD','MYSQL_ROOT_PASSWORD','MYSQL_PORT',
                          'REDIS_PASSWORD','REDIS_TEST_PORT','REDIS_SENTINEL_MASTER','REDIS_MAXMEMORY','REDIS_AOF_FSYNC') {
            $prior = [Environment]::GetEnvironmentVariable($key,'Process')
            if ($null -ne $prior) {
                $inherited[$key] = $prior
                Set-DevProcessVariable $key $null
            }
        }
        & docker.exe @DevCompose @args
        if ($LASTEXITCODE -ne 0) { throw "Local Compose $($args[0]) failed (exit $LASTEXITCODE)" }
    } finally {
        foreach ($key in $inherited.Keys) { Set-DevProcessVariable $key $inherited[$key] }
    }
}

# The booking client appends -consumer to the configured group name.
function Get-BrowserMqGroups {
    $mapping = [ordered]@{}
    foreach ($key in 'BOOKING_MQ_GROUP','BOOKING_NOTICE_GROUP','PROPERTY_EVENTS_GROUP',
                'APP_PHASE3_WORKFLOW_GROUP','APP_PHASE3_SOCIAL_NOTIFICATIONS_GROUP','APP_PHASE3_SOCIAL_INVALIDATION_GROUP',
                'APP_PHASE3_POSTS_BLOOM_GROUP','APP_PHASE3_RANK_GROUP','APP_PHASE4_CHAT_INBOX_GROUP','APP_PHASE4_CHAT_PUSH_GROUP',
                'APP_PHASE4_OWNER_SUMMARY_GROUP','APP_PHASE4_CREATOR_SUMMARY_GROUP') {
        $mapping[$key] = 'browser-' + $key.ToLowerInvariant().Replace('_','-')
    }
    return $mapping
}
