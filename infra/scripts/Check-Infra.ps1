[CmdletBinding()]
param([switch]$IncludeApplications, [switch]$WithTestBackend, [switch]$SkipDatabase)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
Assert-DevDockerTarget
$cfg = Get-DevConfig
$engine = & docker.exe --context desktop-linux info --format '{{.OSType}} {{.ServerVersion}}'
if ($LASTEXITCODE -ne 0 -or $engine -notlike 'linux *') { throw 'Docker Desktop Linux engine unavailable.' }
Write-Host "Docker Desktop $engine"
$services = Invoke-DevCompose ps --all --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}'
foreach ($service in 'mysql','redis','namesrv','broker','dashboard','cache-a','cache-b','cache-c','observer-a','observer-b','observer-c') {
    if (-not ($services -match "^$service\|running\|healthy\|")) { throw "Unhealthy $service" }
}
if (-not ($services -match '^mq-init\|exited\|.*\|0$') -or -not ($services -match '^cache-network\|running\|')) {
    throw 'MQ volume initialization or the Redis network container is not ready.'
}
$ports = @([int]$cfg.MYSQL_PORT, [int]$cfg.REDIS_TEST_PORT, 17379,17380,17381,27379,27380,27381,9876,10911,10909,8082)
foreach ($port in $ports) {
    $client = [Net.Sockets.TcpClient]::new()
    try {
        if (-not $client.ConnectAsync('127.0.0.1',$port).Wait(2500) -or -not $client.Connected) { throw "Unavailable port $port" }
    } finally { $client.Dispose() }
}
if ((Invoke-DevCompose exec -T redis redis-cli ping) -ne 'PONG') { throw 'Test Redis failed PING.' }
$python = Get-DevPython
& $python "$PSScriptRoot/Test-SentinelTopology.py" check-local
if ($LASTEXITCODE -ne 0) { throw 'Redis group, AOF, replica barrier or permit mismatch.' }
& "$PSScriptRoot/Initialize-Topics.ps1" -CheckOnly
if ($WithTestBackend) { & "$PSScriptRoot/Initialize-Topics.ps1" -CheckOnly -TestDatabase }
if (-not $SkipDatabase) {
    & "$PSScriptRoot/Check-Database.ps1"
    if ($WithTestBackend) { & "$PSScriptRoot/Check-Database.ps1" -TestDatabase }
}
if ($IncludeApplications) {
    $backends = @(8088)
    if ($WithTestBackend) { $backends += 18088 }
    foreach ($port in $backends) {
        $url = "http://127.0.0.1:$port/actuator/health/infra"
        try {
            $info = Invoke-RestMethod $url -TimeoutSec 8 -UseBasicParsing
        } catch {
            throw "Backend $port not ready. Check db, redis and cachePermit at $url. Verify the topology before renewing a retired permit."
        }
        if (-not (Test-DevBackendHealth $info)) {
            throw "Backend $port requires db, redis and cachePermit UP. Rebuild and restart an older application with -Restart."
        }
        Write-Host "Backend $port MySQL=UP Redis=UP cachePermit=UP"
    }
    foreach ($port in 5173,5174) {
        $info = Invoke-RestMethod "http://127.0.0.1:$port/api/health" -TimeoutSec 8 -UseBasicParsing
        $indexPage = Invoke-WebRequest "http://127.0.0.1:$port/" -TimeoutSec 8 -UseBasicParsing
        if ($info.application -ne 'enjoy-rent-backend' -or $info.status -ne 'UP' -or $indexPage.StatusCode -ne 200) {
            throw "Vite or API proxy check failed on port $port"
        }
        Write-Host "Vue $port API proxy=UP"
    }
    if ($cfg.BOOKING_MQ_ENABLED -eq 'true') {
        $until = [datetime]::UtcNow.AddSeconds(60)
        $groups = @('enjoy-rent-booking-v1-consumer','enjoy-rent-business-notice-v1')
        if ($cfg.PROPERTY_EVENTS_ENABLED -eq 'true') { $groups += 'enjoy-rent-property-bloom-v2' }
        if ($cfg.PHASE3_ENABLED -eq 'true') {
            $groups += @('enjoy-rent-social-notifications-v1','enjoy-rent-property-stats-invalidation-v1','enjoy-rent-workflow-due-v3','enjoy-rent-post-bloom-v1','enjoy-rent-post-rank-v3')
        }
        if ($cfg.PHASE4_ENABLED -eq 'true') {
            $groups += @('enjoy-rent-chat-inbox-v1','enjoy-rent-chat-push-v1','enjoy-rent-owner-summary-v1','enjoy-rent-creator-summary-v1')
        }
        if ($WithTestBackend) {
            foreach ($browser in (Get-BrowserMqGroups).GetEnumerator()) {
                if ($browser.Key -like 'APP_PHASE4_*' -and $cfg.PHASE4_ENABLED -ne 'true') { continue }
                if ($browser.Key -like 'APP_PHASE3_*' -and $cfg.PHASE3_ENABLED -ne 'true') { continue }
                if ($browser.Key -eq 'PROPERTY_EVENTS_GROUP' -and $cfg.PROPERTY_EVENTS_ENABLED -ne 'true') { continue }
                $name = $browser.Value
                if ($browser.Key -eq 'BOOKING_MQ_GROUP') { $name += '-consumer' }
                $groups += $name
            }
        }
        do {
            $table = (Invoke-RestMethod 'http://127.0.0.1:8082/consumer/group.refresh.all' -TimeoutSec 15 -UseBasicParsing).data
            $online = @($table | Where-Object { $_.count -ge 1 -and $_.address -contains '127.0.0.1:10911' } | ForEach-Object { $_.group })
            $missing = @($groups | Where-Object { $online -notcontains $_ })
            if (-not $missing.Count) { break }
            Start-Sleep -Seconds 2
        } while ([datetime]::UtcNow -lt $until)
        if ($missing.Count) { throw "Missing MQ consumers: $missing" }
        Write-Host "Online selected consumer groups=$($groups.Count)"
    }
}
Write-Host 'All selected checks passed.'
