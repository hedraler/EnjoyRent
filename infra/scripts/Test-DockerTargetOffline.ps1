#Requires -Version 5.1
# Offline regression tests. Shadow docker.exe in this script only, including child scripts.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Processes.ps1"
. "$PSScriptRoot/MqTestSupport.ps1"
$expectedPipe = 'npipe:////./pipe/dockerDesktopLinuxEngine'
$calls = [Collections.Generic.List[string]]::new()
$reply = @{ lines = @($expectedPipe); exitCode = 0 }
function docker.exe {
    $line = $args -join ' '
    $calls.Add($line)
    if ($line -ceq 'context inspect desktop-linux --format {{.Endpoints.docker.Host}}') {
        $global:LASTEXITCODE = $reply.exitCode
        return $reply.lines
    }
    if ($line -match ' compose ' -and $null -ne [Environment]::GetEnvironmentVariable('MYSQL_PORT', 'Process')) {
        throw 'Compose inherited a conflicting process port.'
    }
    if ($reply.failCompose) { throw 'Simulated Compose failure' }
    $global:LASTEXITCODE = 0
    if ($line -like '* exec -T broker cat /home/rocketmq/store/config/consumerOffset.json') {
        $reply.reads++
        if ($reply.reads -eq 1) { $global:LASTEXITCODE = 1; return }
        if ($reply.reads -eq 2) { return '{"dataVersion":{},"offsetTable":' }
        if ($reply.reads -eq 3) { return '{"dataVersion":{},"topicConfigTable":{}}' }
        if ($reply.invalid) { return '{"dataVersion":{},"offsetTable":null}' }
        return '{"dataVersion":{},"offsetTable":{"test@consumer":{"0":2}}}'
    }
}
if ((Get-Command docker.exe).CommandType -ne 'Function') { throw 'Docker mock was not installed.' }

function Assert-DockerRejected([scriptblock]$Action, [string]$Expected) {
    $calls.Clear()
    $rejected = $false
    try { & $Action }
    catch {
        if ($_.Exception.Message -notlike "*$Expected*") { throw }
        $rejected = $true
    }
    if (-not $rejected -or @($calls | Where-Object { $_ -notlike 'context inspect *' }).Count) {
        throw 'An unverified Docker operation was allowed.'
    }
}

foreach ($bad in @(
        @{ lines = @('tcp://example.invalid:2376'); exitCode = 0 },
        @{ lines = @(); exitCode = 0 },
        @{ lines = @($expectedPipe, $expectedPipe); exitCode = 0 },
        @{ lines = @($expectedPipe); exitCode = 1 }
    )) {
    $reply = $bad
    Assert-DockerRejected { Invoke-DevCompose stop --timeout 35 6>$null } 'Linux engine pipe'
    Assert-DockerRejected { Invoke-DevCompose exec -T broker sh mqadmin updateTopic } 'Linux engine pipe'
}

$reply = @{ lines = @($expectedPipe); exitCode = 0 }
Assert-DockerRejected { Invoke-DevCompose -p different-project stop } 'enjoy-rent-dev'
Assert-DockerRejected { Invoke-DevCompose stop --project-name=different-project } 'enjoy-rent-dev'
Assert-DockerRejected { Invoke-DevCompose --context other ps } 'enjoy-rent-dev'
$calls.Clear()
Invoke-DevCompose ps --all
Invoke-DevCompose ps --all
Invoke-DevCompose exec -T broker cat /home/rocketmq/store/config/topics.json
if (@($calls | Where-Object { $_ -like 'context inspect *' }).Count -ne 1) {
    throw 'Repeated read-only polls must share the initial context inspection.'
}
$reply.lines = @('npipe:////./pipe/otherEngine')
Assert-DockerRejected { Invoke-DevCompose stop --timeout 35 } 'Linux engine pipe'
$reply.lines = @($expectedPipe)
$calls.Clear()
Invoke-DevCompose stop --timeout 35 6>$null
if ($calls.Count -ne 2 -or $calls[1] -cnotlike '--context desktop-linux compose --env-file * -p enjoy-rent-dev -f * -f * stop --timeout 35') {
    throw 'Expected a stop of the local project only.'
}
$calls.Clear()
Invoke-DevCompose up -d --pull missing --wait --wait-timeout 200
Invoke-DevCompose exec -T observer-a redis-cli -p 27379 ping
Invoke-DevCompose restart --no-deps -t 40 broker
if ($calls.Count -ne 6 -or $calls[1] -notlike '* up -d --pull missing --wait --wait-timeout 200' -or
    $calls[3] -notlike '* exec -T observer-a redis-cli -p 27379 ping' -or
    $calls[5] -notlike '* restart --no-deps -t 40 broker') {
    throw 'Expected a fresh inspection before each operation, preserving service options.'
}
Write-Host 'Docker target mock checks passed. No external commands were used.'

# Exercise the launcher with fabricated conflicting names. Do not run Docker, Java or Node.
$conflicts = @('MYSQL_PORT','REDIS_DATABASE','SPRING_DATA_REDIS_DATABASE','APP_BOOKING_NAMESRV',
    'APP_OWNER_IDENTITYKEYFILE','APP_PHASE3_WORKFLOW_GROUP','APP_FILES_STORAGE_ROOT',
    'SPRING_CONFIG_ADDITIONAL_LOCATION','SPRING_DATASOURCE_HIKARI_JDBC_URL','JWT_ISSUER',
    'APP_CACHE_TOPOLOGY_MANIFEST','JAVA_TOOL_OPTIONS','APP_AUTH_REDISNAMESPACE','DEMO_PASSWORD')
$original = @{}
try {
    foreach ($key in $conflicts) {
        $original[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        Set-DevProcessVariable $key 'fixture'
    }
    $backend = Get-DevChildSettings @{ MYSQL_PORT='13306'; JWT_ISSUER='local-test'; REDIS_DATABASE='13' }
    $frontend = Get-DevChildSettings @{ ENJOY_BACKEND_PORT='8088' }
    if ($backend.MYSQL_PORT -ne '13306' -or $backend.JWT_ISSUER -ne 'local-test' -or
        $backend.REDIS_DATABASE -ne '13' -or $frontend.ENJOY_BACKEND_PORT -ne '8088') {
        throw 'The launcher lost its own child settings.'
    }
    foreach ($key in $conflicts) {
        if (!$frontend.ContainsKey($key) -or $null -ne $frontend[$key]) { throw "Frontend inherited $key" }
        if ($key -notin @('MYSQL_PORT','JWT_ISSUER','REDIS_DATABASE') -and
            (!$backend.ContainsKey($key) -or $null -ne $backend[$key])) { throw "Backend inherited $key" }
    }
    Invoke-DevCompose config --quiet
    if ($env:MYSQL_PORT -ne 'fixture') { throw 'Caller environment not restored after a successful launch.' }
    $reply.failCompose = $true
    try { Invoke-DevCompose config --quiet; throw 'Missing mock failure.' }
    catch { if ($_.Exception.Message -ne 'Simulated Compose failure') { throw } }
    if ($env:MYSQL_PORT -ne 'fixture') { throw 'Caller environment not restored on failure.' }
} finally {
    foreach ($key in $original.Keys) { Set-DevProcessVariable $key $original[$key] }
}
Write-Host 'Child environment isolation checks passed.'

# Fresh checkouts must not need write access to the global Node installation.
$previousNpmCache = [Environment]::GetEnvironmentVariable('NPM_CONFIG_CACHE','Process')
try {
    Set-DevProcessVariable 'NPM_CONFIG_CACHE' 'unwritable-fixture'
    $install = @(Get-DevNpmInstallArguments)
    $cache = [array]::IndexOf($install, '--cache')
    if ($install[0] -ne 'ci' -or $cache -lt 1 -or
        $install[$cache + 1] -ne (Join-Path $DevState 'npm-cache') -or
        '--include=dev' -notin $install -or $env:NPM_CONFIG_CACHE -ne 'unwritable-fixture') {
        throw 'The locked frontend install must select the workspace cache without changing the caller.'
    }
} finally {
    Set-DevProcessVariable 'NPM_CONFIG_CACHE' $previousNpmCache
}
Write-Host 'Local npm cache checks passed.'

$checks = @{ status = 'UP'; components = @{ db = @{status='UP'}; redis = @{status='UP'} } }
if (Test-DevBackendHealth $checks) { throw 'An application without the permit indicator was accepted.' }
$checks.components.cachePermit = @{status='UP'}
if (-not (Test-DevBackendHealth $checks)) { throw 'A healthy application was rejected.' }
foreach ($component in 'db','redis','cachePermit') {
    $checks.components[$component].status = 'DOWN'
    if (Test-DevBackendHealth $checks) { throw "An unavailable $component was accepted." }
    $checks.components[$component].status = 'UP'
}
Write-Host 'Application permit checks passed.'

$reply = @{ lines = @($expectedPipe); exitCode = 0; reads = 0 }
$checkpoint = Get-MqCheckpoint 'consumerOffset'
if ($reply.reads -ne 4 -or $checkpoint -notmatch 'test@consumer') {
    throw 'A transient Broker file replacement must be retried until a complete snapshot arrives.'
}
$reply.invalid = $true
try { $null = Get-MqCheckpoint 'consumerOffset'; throw 'A corrupt Broker checkpoint was accepted.' }
catch { if ($_.Exception.Message -notlike 'Could not read a complete Broker checkpoint*') { throw } }
if ($reply.reads -ne 10) { throw 'Expected a bounded checkpoint retry.' }
Write-Host 'Broker checkpoint mock checks passed.'
