[CmdletBinding()]
param([switch]$WithJava)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
$oldPassword = $env:REDIS_SIM_PASSWORD
$oldPython = $env:ENJOY_PYTHON
$python = Get-DevPython
$tool = Join-Path $PSScriptRoot 'Test-SentinelTopology.py'
$inventory = Join-Path $DevState ("sentinel-test-" + [Guid]::NewGuid().ToString('N') + '.json')
function Invoke-Topology([string]$Action) {
    & $python $tool $Action --state $inventory @args
    if ($LASTEXITCODE -ne 0) { throw "Disposable Redis operation failed ($Action)" }
}
function Invoke-TopologyMaven([string]$Suite) {
    $state = Get-Content -LiteralPath $inventory -Raw -Encoding UTF8 | ConvertFrom-Json
    $peers = ($state.sentinels | ForEach-Object { "127.0.0.1:$_" }) -join ','
    $permit = Join-Path $state.root 'permit.properties'
    & mvn.cmd -f backend/pom.xml "-Dtest=$Suite" "-Dtest.sentinel.state=$inventory" "-Dproperty.it.sentinels=$peers" "-Dproperty.it.permit=$permit" "-Dtest.mysql.port=$((Get-DevConfig).MYSQL_PORT)" '-DargLine=-Xmx768m -XX:ActiveProcessorCount=4' test
    if ($LASTEXITCODE -ne 0) { throw "Sentinel IT failed ($Suite)" }
}
Push-Location -LiteralPath $DevRoot
try {
    [void][IO.Directory]::CreateDirectory($DevState)
    $env:REDIS_SIM_PASSWORD = [Guid]::NewGuid().ToString('N') + [Guid]::NewGuid().ToString('N')
    $env:ENJOY_PYTHON = $python
    Invoke-Topology start --docker-image redis:7.4
    Invoke-Topology replicated
    if ($WithJava) {
        Use-DevJava
        Invoke-TopologyMaven 'RedisTopologyIT,RedissonBloomHttpIT,PropertyEventSentinelHttpIT'
        Invoke-TopologyMaven 'CacheSentinelHttpIT'
    } else {
        Invoke-Topology crash
        Invoke-Topology authorize
    }
    Invoke-Topology rejoin
    Invoke-Topology replicated
    Invoke-Topology failover
    Invoke-Topology authorize
    Invoke-Topology replicated
    if ($WithJava) { Invoke-TopologyMaven 'RedisTopologyIT' }
} finally {
    try { if (Test-Path -LiteralPath $inventory) { Invoke-Topology stop } }
    finally {
        $env:REDIS_SIM_PASSWORD = $oldPassword
        $env:ENJOY_PYTHON = $oldPython
        Pop-Location
    }
}
