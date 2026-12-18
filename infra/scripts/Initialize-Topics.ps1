[CmdletBinding()]
param([switch]$CheckOnly, [switch]$TestDatabase)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
Assert-DevDockerTarget

# Types follow DomainOutbox.Channel and BookingMq.sendAt. Never mutate an existing topic.
$topics = [ordered]@{
    'booking-payment-timeout' = 'DELAY'
    'booking-events' = 'NORMAL'
    'property-events' = 'NORMAL'
    'social-events' = 'NORMAL'
    'post-events' = 'NORMAL'
    'workflow-due' = 'DELAY'
    'conversation-events' = 'NORMAL'
    'workspace-events' = 'NORMAL'
}
$prefix = if ($TestDatabase) { 'enjoy-rent-browser-' } else { 'enjoy-rent-' }
function Get-DashboardData([string]$Path) {
    # Dashboard can serve its HTML before the Broker's metadata becomes available.
    $until = [datetime]::UtcNow.AddSeconds(60)
    do {
        try {
            $result = Invoke-RestMethod -TimeoutSec 8 -Uri "http://127.0.0.1:8082/$Path" -UseBasicParsing
            if ($result.status -eq 0 -and $null -ne $result.data) {
                if ($Path -ne 'cluster/list.query' -or $result.data.brokerServer.'enjoy-rent-broker'.'0'.brokerActive -eq 'true') {
                    return $result.data
                }
            }
        } catch {
            # Do not leak a native error response or retry mutating commands.
        }
        Start-Sleep -Seconds 2
    } while ([datetime]::UtcNow -lt $until)
    throw "Dashboard could not inspect $Path within 60 seconds."
}
$cluster = Get-DashboardData 'cluster/list.query'
if ($cluster.brokerServer.'enjoy-rent-broker'.'0'.brokerActive -ne 'true') {
    throw 'The local broker is not active in RocketMQ Dashboard.'
}
$known = (Get-DashboardData 'topic/list.query').topicList
foreach ($entry in $topics.GetEnumerator()) {
    $name = $prefix + $entry.Key
    $kind = $entry.Value
    if ($known -notcontains $name) {
        if ($CheckOnly) { throw "Missing topic $name" }
        $log = Invoke-DevCompose exec -T broker sh mqadmin updateTopic -n namesrv:9876 -b 127.0.0.1:10911 -t $name -a "+message.type=$kind" -r 4 -w 4
        if (-not ($log -match 'create topic .*success') -or $log -match 'SubCommandException|command failed') {
            throw "Could not create $name"
        }
    }
    $config = @(Get-DashboardData "topic/examineTopicConfig.query?topic=$name")
    $route = Get-DashboardData "topic/route.query?topic=$name"
    if ($config.Count -ne 1 -or $config[0].messageType -ne $kind -or $config[0].perm -ne 6 -or
        $config[0].readQueueNums -lt 1 -or $config[0].writeQueueNums -lt 1 -or
        $route.brokerDatas[0].cluster -ne 'EnjoyRentCluster' -or $route.brokerDatas[0].brokerAddrs.'0' -ne '127.0.0.1:10911') {
        throw "Unexpected type, permissions or broker address for $name. Verify existing data before making changes."
    }
    Write-Host "Verified $name ($kind)"
}
