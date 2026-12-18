#Requires -Version 5.1
[CmdletBinding(DefaultParameterSetName='Standalone')]
param(
    [Parameter(ParameterSetName='Standalone')][switch]$WithSentinelLock,
    [Parameter(Mandatory,ParameterSetName='Lock')][switch]$SentinelLockOnly,
    [Parameter(Mandatory,ParameterSetName='Http')][switch]$SentinelHttpOnly,
    [Parameter(Mandatory,ParameterSetName='Payment')][switch]$SentinelPaymentOnly
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
$cfg = Get-DevConfig
$run = Join-Path $DevState ('redis-cache-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$mavenOptions = @('-B','-ntp','-f','backend/pom.xml','-DargLine=-Xmx768m -XX:ActiveProcessorCount=4')
$saved = @{}
$redisSettings = @('SPRING_DATA_REDIS_PASSWORD','SPRING_DATA_REDIS_SENTINEL_PASSWORD','SPRING_DATA_REDIS_URL',
    'SPRING_DATA_REDIS_HOST','SPRING_DATA_REDIS_PORT','SPRING_DATA_REDIS_DATABASE','SPRING_DATA_REDIS_USERNAME',
    'SPRING_DATA_REDIS_SENTINEL_MASTER','SPRING_DATA_REDIS_SENTINEL_NODES','SPRING_DATA_REDIS_SENTINEL_USERNAME',
    'SPRING_APPLICATION_JSON','SPRING_CONFIG_LOCATION','SPRING_PROFILES_ACTIVE')
foreach ($name in ($redisSettings + @('REDIS_TEST_PORT','JAVA_HOME','Path'))) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name,'Process')
}
$secretValues = @(
    foreach ($key in $cfg.Keys) {
        if ($cfg[$key] -and $key -match '(PASSWORD|_KEY|_SECRET|_TOKEN)$') { $cfg[$key] }
    }
)

function Invoke-RedisCacheSuite([string]$Name, [string[]]$Suites, [string[]]$Options) {
    $log = Join-Path $run "$Name.log"
    $maven = Get-Command mvn.cmd -CommandType Application -ErrorAction Stop | Select-Object -First 1 -ExpandProperty Source
    $arguments = $mavenOptions + @("-Dtest=$($Suites -join ',')") + $Options + @('test')
    $writer = [IO.StreamWriter]::new($log,$false,[Text.UTF8Encoding]::new($false))
    $writer.AutoFlush = $true
    Write-Host "Starting $Name. Log: $log"
    try {
        # Windows PowerShell wraps ordinary native stderr as ErrorRecord.
        $ErrorActionPreference = 'Continue'
        & $maven @arguments 2>&1 | ForEach-Object {
            $line = "$_" -replace '\x1B\[[0-9;]*[mK]', ''
            if ($line -match '(?i)(accessToken|refreshToken|Authorization:|Bearer\s+|password\s*[:=]|BEGIN .*PRIVATE KEY|eyJ[\w-]+\.[\w-]+\.)') {
                $line = '[credential-related output omitted]'
            } else {
                foreach ($value in $secretValues) { $line = $line.Replace($value,'[redacted]') }
            }
            $writer.WriteLine($line)
            if ($line -match '^GUARDS_|^BLOOM_|^PROPERTY_MIXED |^\[INFO\] (Tests run:|BUILD )|^\[ERROR\]') { Write-Host $line }
        }
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = 'Stop'
        $writer.Dispose()
    }
    if ($exitCode -ne 0) { throw "$Name failed (exit $exitCode). See $log" }
    $output = [IO.File]::ReadAllText($log,[Text.Encoding]::UTF8)
    foreach ($suite in $Suites) {
        $class = [regex]::Escape(($suite -split '#')[0])
        if ($output -notmatch "Tests run: [1-9]\d*, Failures: 0, Errors: 0, Skipped: 0, .* -- in [\w.]+\.$class\b") {
            throw "Missing successful test result for $suite. See $log"
        }
    }
    if ($Name -eq 'sentinel-http' -and
        $output -notmatch 'GUARDS_HOT requests=100 responses=\{200=100\} content_selects=1 version_selects=1 .*timeouts=0 acquire_timeouts=0 late_owners=0 fallbacks=0') {
        throw "The two HTTP nodes did not serve the entire hot-key burst from one load. See $log"
    }
    if ($Name -eq 'sentinel-lock') {
        $warm = [regex]::Matches($output,'GUARDS_FIRST_USE trial=[234] acquire_ms=([0-9.]+)')
        if ($warm.Count -ne 3) { throw "Missing warm lock measurements. See $log" }
        foreach ($sample in $warm) {
            if ([double]::Parse($sample.Groups[1].Value,[Globalization.CultureInfo]::InvariantCulture) -gt 200) {
                Write-Warning 'A warm lock exceeded the 200 ms HTTP budget. Check Redis AOF settings and run -SentinelHttpOnly.'
                break
            }
        }
    }
}

Push-Location -LiteralPath $DevRoot
try {
    Use-DevJava
    foreach ($name in $redisSettings) { [Environment]::SetEnvironmentVariable($name,[NullString]::Value,'Process') }
    [void][IO.Directory]::CreateDirectory($run)
    if (-not $SentinelLockOnly -and ($cfg.MYSQL_PORT -notmatch '^[1-9]\d{0,4}$' -or [int]$cfg.MYSQL_PORT -gt 65535)) {
        throw 'Invalid MYSQL_PORT'
    }
    if ($PSCmdlet.ParameterSetName -eq 'Standalone') {
        if ($cfg.REDIS_TEST_PORT -notmatch '^[1-9]\d{0,4}$' -or [int]$cfg.REDIS_TEST_PORT -gt 65535) { throw 'Invalid REDIS_TEST_PORT' }
        if ([int]$cfg.REDIS_TEST_PORT -in 17379,17380,17381) { throw 'Test Redis must be separate from the development nodes.' }
        $env:REDIS_TEST_PORT = $cfg.REDIS_TEST_PORT
        $tests = @('BusinessCacheRedisIT','VersionedCacheRedisIT','PropertyIdBloomIT','RedissonPropertyBloomIT',
                   'PublicCacheGuardsIT#coldHotReadsCapacityRateAndLease')
        Invoke-RedisCacheSuite 'standalone' $tests @('-Dtest.mysql.host=127.0.0.1',"-Dtest.mysql.port=$($cfg.MYSQL_PORT)",
            '-Dtest.redis.host=127.0.0.1',"-Dtest.redis.port=$($cfg.REDIS_TEST_PORT)")
    }
    if ($WithSentinelLock -or $PSCmdlet.ParameterSetName -ne 'Standalone') {
        # A fresh JVM measures first use. Credentials stay out of the command line.
        $peers = @($cfg.REDIS_SENTINEL_NODES -split ',' | ForEach-Object { $_.Trim() } | Select-Object -Unique)
        if ($peers.Count -ne 3 -or !$cfg.REDIS_PASSWORD -or $cfg.REDIS_SENTINEL_MASTER -notmatch '^[A-Za-z0-9_.-]+$') {
            throw 'Expected a local Redis master name, password and three distinct Sentinel peers.'
        }
        foreach ($peer in $peers) {
            if ($peer -notmatch '^127\.0\.0\.1:([1-9]\d{0,4})$' -or [int]$Matches[1] -gt 65535) {
                throw 'The local Sentinel probe only supports IPv4 loopback peers.'
            }
        }
        $env:SPRING_DATA_REDIS_PASSWORD = $cfg.REDIS_PASSWORD
        $env:SPRING_DATA_REDIS_SENTINEL_PASSWORD = $cfg.REDIS_PASSWORD
        if ($cfg.REDIS_SENTINEL_PASSWORD) { $env:SPRING_DATA_REDIS_SENTINEL_PASSWORD = $cfg.REDIS_SENTINEL_PASSWORD }
        $localAck = $cfg.BUSINESS_CACHE_REPLICA_ACK_ENABLED
        if ($null -eq $localAck) { $localAck = (Get-DevConfig (Join-Path $DevRoot '.env.example')).BUSINESS_CACHE_REPLICA_ACK_ENABLED }
        $ack = if ($localAck -eq 'true') { 'true' } else { 'false' }
        Write-Host "Local delayed replica acknowledgement request enabled: $ack"
        $sentinelOptions = @("-Dapp.business-cache.replica-ack-enabled=$ack",
            "-Dspring.data.redis.sentinel.master=$($cfg.REDIS_SENTINEL_MASTER)",
            "-Dspring.data.redis.sentinel.nodes=$($peers -join ',')")
        if ($SentinelHttpOnly -or $SentinelPaymentOnly) {
            # Keep the real master permit read-only and isolate test keys from both app databases.
            $permit = Join-Path $DevRoot $cfg.CACHE_MASTER_PERMIT_FILE
            if (-not (Test-Path -LiteralPath $permit -PathType Leaf)) { throw 'Missing master permit. Run Start-Infra.ps1 first.' }
            $httpOptions = $sentinelOptions + @("-Dapp.cache.topology.manifest=$permit",
                '-Dspring.data.redis.database=14','-Dtest.mysql.host=127.0.0.1',"-Dtest.mysql.port=$($cfg.MYSQL_PORT)")
            if ($SentinelPaymentOnly) {
                Invoke-RedisCacheSuite 'sentinel-payment' @('PropertyPaymentLoadIT') ($httpOptions + @('-Dtest.payment.publication=true'))
            } else {
                Invoke-RedisCacheSuite 'sentinel-http' @('PublicCacheGuardsIT#coldHotReadsCapacityRateAndLease') ($httpOptions + @('-Dtest.guards.sentinel=true'))
            }
        } else {
            Invoke-RedisCacheSuite 'sentinel-lock' @('PublicCacheGuardsIT#firstAndSubsequentSentinelLockCalls') (
                $sentinelOptions + @('-Dtest.guards.lock-probe=true'))
        }
    }
} finally {
    foreach ($name in $saved.Keys) {
        if ($null -eq $saved[$name]) { [Environment]::SetEnvironmentVariable($name,[NullString]::Value,'Process') }
        else { [Environment]::SetEnvironmentVariable($name,$saved[$name],'Process') }
    }
    Pop-Location
}
