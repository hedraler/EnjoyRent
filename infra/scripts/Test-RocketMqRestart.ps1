# Intentionally restarts only this local project's broker and the dashboard that shares its network.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/MqTestSupport.ps1"

function Get-MqServiceSnapshot([string]$Service) {
    $id = Invoke-DevCompose ps -q $Service
    if ($id -notmatch '^[a-f0-9]{64}$') { throw "Expected a single running $Service container" }
    $started = & docker.exe --context desktop-linux inspect --format '{{.State.StartedAt}}' $id
    if ($LASTEXITCODE -ne 0 -or -not $started) { throw "Could not verify $Service start time" }
    if ($Service -eq 'broker') {
        $mounts = & docker.exe --context desktop-linux inspect --format '{{json .Mounts}}' $id | ConvertFrom-Json
        $store = @($mounts | Where-Object { $_.Destination -eq '/home/rocketmq/store' })
        if ($LASTEXITCODE -ne 0 -or $store.Count -ne 1 -or $store[0].Name -cne 'enjoy-rent-dev_mq-data') {
            throw 'Expected the dedicated enjoy-rent-dev_mq-data volume.'
        }
    }
    return [pscustomobject]@{ Id = $id; Started = $started }
}

function Wait-MqProbe([string]$Topic) {
    $until = [datetime]::UtcNow.AddSeconds(120)
    do {
        try {
            $state = Invoke-DevCompose ps --format '{{.Service}}|{{.Health}}'
            if (($state -match '^broker\|healthy$') -and ($state -match '^dashboard\|healthy$')) {
                Assert-MqDashboardRoute $Topic
                $stats = Get-MqDashboardResult "topic/stats.query?topic=$Topic"
                $values = @($stats.offsetTable.PSObject.Properties.Value)
                if ($values.Count -eq 1 -and $values[0].minOffset -eq 0 -and $values[0].maxOffset -eq 2) {
                    Write-Host 'MQ_DASHBOARD_ROUTE=127.0.0.1:10911 QUEUE_MIN=0 QUEUE_MAX=2'
                    return
                }
            }
        } catch {
            # Startup can make the dashboard briefly unavailable after the network namespace changes.
            $reason = $_.Exception.Message
        }
        Start-Sleep -Seconds 2
    } while ([datetime]::UtcNow -lt $until)
    throw "Broker health, dashboard route or queue offsets not restored. $reason"
}

function Wait-MqBusinessTopics([switch]$WithTestBackend) {
    # The topic configuration API can lag behind the queue stats and the port health checks.
    $until = [datetime]::UtcNow.AddSeconds(90)
    do {
        try {
            & "$PSScriptRoot/Initialize-Topics.ps1" -CheckOnly
            if ($WithTestBackend) { & "$PSScriptRoot/Initialize-Topics.ps1" -CheckOnly -TestDatabase }
            return
        } catch {
            $reason = $_.Exception.Message
            Write-Host "Waiting for complete Dashboard topic information. $reason"
            Start-Sleep -Seconds 3
        }
    } while ([datetime]::UtcNow -lt $until)
    throw "Business topic checks have not recovered. $reason"
}

Invoke-IsolatedMqTest -UseBrokerApi -Run {
    param($prefix)
    $broker = Get-MqServiceSnapshot 'broker'
    $dashboard = Get-MqServiceSnapshot 'dashboard'
    $nameServer = Get-MqServiceSnapshot 'namesrv'
    $network = & docker.exe --context desktop-linux inspect --format '{{.HostConfig.NetworkMode}}' $dashboard.Id
    if ($LASTEXITCODE -ne 0 -or $network -cne "container:$($broker.Id)") { throw 'Unexpected dashboard network namespace.' }
    $onlineBefore = @(Get-OnlineBusinessGroups)
    $output = Invoke-MqTestMaven 'RocketMqBrokerRestartIT#beforeRestart' @() 'surefire:test'
    $output | Write-Output
    $receipt = @($output -cmatch '^BROKER_RESTART_PROBE_ACK=[0-9A-Fa-f]{32,64}$')
    if ($receipt.Count -ne 1) { throw 'No unique Broker send receipt. Refusing to restart.' }
    $id = ($receipt[0] -split '=')[1]
    Wait-MqProbe "$prefix-notice"
    # The default broker flushes offsets asynchronously. Wait for this group's real checkpoint.
    $until = [datetime]::UtcNow.AddSeconds(30)
    do {
        $file = Get-MqCheckpoint 'consumerOffset'
        if ($file -match [regex]::Escape("$prefix-notice@$prefix-inbox")) { break }
        Start-Sleep -Seconds 1
    } while ([datetime]::UtcNow -lt $until)
    if (-not ($file -match [regex]::Escape("$prefix-notice@$prefix-inbox"))) {
        throw 'The probe consumer offset has not been checkpointed. Refusing to restart.'
    }
    try {
        Invoke-DevCompose stop -t 20 dashboard
        Invoke-DevCompose restart --no-deps -t 40 broker
    } finally {
        # Restore both services even if the restart command itself fails. Never recreate or remove a volume.
        Invoke-DevCompose up -d --no-deps --no-recreate broker
        Invoke-DevCompose up -d --no-deps --no-recreate dashboard
    }
    Wait-MqProbe "$prefix-notice"
    $currentBroker = Get-MqServiceSnapshot 'broker'
    $currentDashboard = Get-MqServiceSnapshot 'dashboard'
    $currentNameServer = Get-MqServiceSnapshot 'namesrv'
    if ($currentBroker.Id -ne $broker.Id -or $currentBroker.Started -eq $broker.Started -or
        $currentDashboard.Id -ne $dashboard.Id -or $currentDashboard.Started -eq $dashboard.Started -or
        $currentNameServer.Id -ne $nameServer.Id -or $currentNameServer.Started -ne $nameServer.Started) {
        throw 'Unexpected container identity or restart timestamps.'
    }
    Write-Host "MQ_BROKER_STARTED=$($currentBroker.Started) DASHBOARD_STARTED=$($currentDashboard.Started) NAMESRV_UNCHANGED=true"
    Invoke-MqTestMaven 'RocketMqBrokerRestartIT#afterRestart' @("-Dtest.mq.receipt=$id") 'surefire:test'
    Wait-MqBusinessTopics -WithTestBackend:([bool]($onlineBefore -match '^browser-'))
    $until = [datetime]::UtcNow.AddSeconds(90)
    do {
        $onlineNow = @(Get-OnlineBusinessGroups)
        $missing = @($onlineBefore | Where-Object { $onlineNow -notcontains $_ })
        if (-not $missing.Count) { break }
        Start-Sleep -Seconds 2
    } while ([datetime]::UtcNow -lt $until)
    if ($missing.Count) { throw "Consumer groups did not reconnect: $missing" }
    Write-Host "MQ_BUSINESS_GROUPS_RECONNECTED=$($onlineBefore.Count)"
}
