# Use -WithHttp to run the isolated HTTP workflow. -UseBrokerApi manages this run's topics via Java.
[CmdletBinding()]
param([switch]$WithHttp, [switch]$UseBrokerApi)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/MqTestSupport.ps1"

$config = Get-DevConfig
if ($config.MYSQL_TEST_USER -cnotmatch '^enjoy_rent_test[a-z0-9_]{0,17}$' -or
    $config.MYSQL_TEST_USER -eq $config.MYSQL_USER -or [string]::IsNullOrWhiteSpace($config.MYSQL_TEST_PASSWORD) -or
    $config.MYSQL_TEST_PASSWORD -ceq $config.MYSQL_PASSWORD) {
    throw 'A dedicated local test account is required. Run Init-Database.ps1 first.'
}
foreach ($name in 'MYSQL_TEST_USER','MYSQL_TEST_PASSWORD','MYSQL_USER') {
    $override = [Environment]::GetEnvironmentVariable($name, 'Process')
    if ($null -ne $override -and $override -cne $config[$name]) { throw "Conflicting process setting: $name" }
}
foreach ($name in 'MYSQL_PORT','REDIS_TEST_PORT') {
    if ($config[$name] -notmatch '^[1-9][0-9]{0,4}$' -or [int]$config[$name] -gt 65535) { throw "Invalid $name" }
}
$suite = if ($WithHttp) { 'WorkflowLiveIT' } else { 'BookingBrokerRecoveryIT' }
Invoke-IsolatedMqTest -UseBrokerApi:$UseBrokerApi -Run {
    Invoke-MqTestMaven $suite @("-Dtest.mysql.port=$($config.MYSQL_PORT)", "-Dtest.redis.port=$($config.REDIS_TEST_PORT)")
}
