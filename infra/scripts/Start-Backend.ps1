[CmdletBinding()]
param([switch]$SkipBuild, [switch]$TestDatabase, [switch]$Restart)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Processes.ps1"
Use-DevJava
$cfg = Get-DevConfig
$name = if ($TestDatabase) { 'backend-test' } else { 'backend' }
$port = if ($TestDatabase) { 18088 } else { 8088 }
$health = "http://127.0.0.1:$port/actuator/health/infra"
$current = Get-DevProcess $name
if ($current -and -not $Restart) { Wait-DevService $current $name $health; return }
if (-not $SkipBuild) {
    & mvn.cmd -f (Join-Path $DevRoot 'backend/pom.xml') '-DskipTests' package
    if ($LASTEXITCODE -ne 0) { throw 'Maven package failed.' }
}
$jar = Join-Path $DevRoot 'backend/target/enjoy-rent-backend-1.0-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw 'Run Start-Backend.ps1 without -SkipBuild to package the service.' }
if (-not (Test-Path -LiteralPath (Join-Path $DevRoot $cfg.CACHE_MASTER_PERMIT_FILE))) { throw 'Missing master permit. Run Start-Infra.ps1 first.' }
Push-Location -LiteralPath $DevRoot
try {
    # Both Java services use the same stable HMAC key. Never replace a running service
    # or create other keys before proving that its owner identities can be preserved.
    $identity = $cfg.OWNER_IDENTITY_KEY_FILE
    if (-not $identity) { throw 'Missing OWNER_IDENTITY_KEY_FILE. Restore the local configuration.' }
    if (-not (Test-Path -LiteralPath $identity -PathType Leaf) -and
        ($current -or (Get-DevProcess 'backend') -or (Get-DevProcess 'backend-test'))) {
        throw 'A local backend is still using its owner identity key. Restore the matching file before restarting.'
    }
    $preflight = @('identity-key')
    if ($TestDatabase) { $preflight += '--test' }
    & (Get-DevPython) -X utf8 -B (Join-Path $PSScriptRoot 'database/main.py') @preflight
    if ($LASTEXITCODE -ne 0) { throw 'Owner identity key verification failed. Existing services were not stopped.' }
    $keys = $cfg.JWT_KEY_DIRECTORY
    if (-not (Test-Path -LiteralPath "$keys/jwt-public.pem") -and -not (Test-Path -LiteralPath "$keys/jwt-private.pem") -and $keys -eq '.local/keys') {
        & java.exe infra/scripts/GenerateJwtKeys.java
        if ($LASTEXITCODE -ne 0) { throw 'Local JWT provisioning failed.' }
    }
    if (-not (Test-Path -LiteralPath "$keys/jwt-public.pem") -or -not (Test-Path -LiteralPath "$keys/jwt-private.pem")) {
        throw 'Missing JWT key file. Restore the matching local key pair.'
    }
    $settings = @{}
    foreach ($key in (Get-DevConfig (Join-Path $DevRoot '.env.example')).Keys) {
        if ($key -notmatch '^MYSQL_ROOT_|^MYSQL_TEST_|^DEMO_|^REDIS_TEST_') { $settings[$key]=$cfg[$key] }
    }
    $settings.SERVER_ADDRESS = '127.0.0.1'
    $settings.SERVER_PORT = "$port"
    # The local application exposes more than 100 route templates. Keep the metric series bounded.
    $settings.MANAGEMENT_METRICS_WEB_SERVER_MAXURITAGS = '256'
    $settings.SPRING_PROFILES_ACTIVE = 'demo'
    $settings.APP_INFRA_HOST = '127.0.0.1'
    if ($TestDatabase) {
        if ($cfg.MYSQL_TEST_DATABASE -notmatch '^enjoy_rent_test[a-z0-9_]*$' -or $cfg.MYSQL_TEST_DATABASE -eq $cfg.MYSQL_DATABASE -or $cfg.MYSQL_TEST_USER -eq $cfg.MYSQL_USER) {
            throw 'Browser tests require an isolated database and account.'
        }
        foreach ($key in 'DATABASE','USER','PASSWORD') { $settings["MYSQL_$key"]=$cfg["MYSQL_TEST_$key"] }
        $settings.REDIS_DATABASE = '13'
        $settings.JWT_ISSUER = 'enjoy-rent-browser'
        $settings.JWT_AUDIENCE = 'enjoy-rent-browser-web'
        $settings.AUTH_REDIS_NAMESPACE = 'enjoy-rent:browser:auth'
        $settings.BUSINESS_CACHE_REDIS_PREFIX = 'enjoy-rent:browser:biz:'
        $settings.CHAT_REDIS_CHANNEL = 'enjoy-rent:browser:chat'
        $settings.COUPON_REDIS_PREFIX = 'enjoy-rent:browser:coupon:'
        $settings.FILE_STORAGE_ROOT = '.local/windows-dev/test-uploads'
        $settings.WS_ALLOWED_ORIGINS = 'http://127.0.0.1:5273,http://127.0.0.1:5274,http://127.0.0.1:5373,http://127.0.0.1:5374'
        $topics = @{
            BOOKING_MQ_TOPIC='booking-payment-timeout'; BOOKING_NOTICE_TOPIC='booking-events'
            PROPERTY_EVENTS_TOPIC='property-events'; SOCIAL_EVENTS_TOPIC='social-events'; POST_EVENTS_TOPIC='post-events'
            WORKFLOW_DUE_TOPIC='workflow-due'; CONVERSATION_EVENTS_TOPIC='conversation-events'; WORKSPACE_EVENTS_TOPIC='workspace-events'
        }
        foreach ($key in $topics.Keys) { $settings[$key]='enjoy-rent-browser-' + $topics[$key] }
        foreach ($group in (Get-BrowserMqGroups).GetEnumerator()) {
            $settings[$group.Key] = $group.Value
        }
    }
    if ($current) { Stop-DevProcess $name }
    Assert-DevPortFree $port
    # Keep the running JAR separate from Maven's target file on Windows.
    $copy = Join-Path $DevState "$name.jar"
    Copy-Item -LiteralPath $jar -Destination $copy -Force
    $process = Start-DevProcess $name "$env:JAVA_HOME\bin\java.exe" @('-Xms128m','-Xmx640m','-XX:ActiveProcessorCount=4','-Dfile.encoding=UTF-8','-jar',('"' + $copy + '"')) $DevRoot $settings
    Wait-DevService $process $name $health
} finally { Pop-Location }
