# Local-only support for the two explicit RocketMQ test entry points.
. "$PSScriptRoot/Common.ps1"

function Get-MqDashboardResult([string]$Path) {
    $reply = Invoke-RestMethod -Uri "http://127.0.0.1:8082/$Path" -UseBasicParsing -TimeoutSec 6 -MaximumRedirection 0
    if ($reply.status -ne 0 -or $null -eq $reply.data) { throw "Dashboard query failed: $Path" }
    return $reply.data
}

function Get-CurrentMqGroups {
    # Dashboard 2.1.0 keeps groupList.query in memory even when an offline group was removed.
    for ($attempt = 1; $attempt -le 4; $attempt++) {
        try { return Get-MqDashboardResult 'consumer/group.refresh.all' }
        catch {
            if ($attempt -eq 4) { throw }
            Start-Sleep -Seconds 2
        }
    }
}

function Get-OnlineBusinessGroups {
    Get-CurrentMqGroups | Where-Object {
        $_.count -ge 1 -and $_.address -contains '127.0.0.1:10911' -and
            $_.group -match '^(enjoy-rent-(?!accept-)|browser-)'
    } | ForEach-Object { $_.group }
}

function Assert-MqDashboardRoute([string]$Topic) {
    $cluster = Get-MqDashboardResult 'cluster/list.query'
    $route = Get-MqDashboardResult "topic/route.query?topic=$Topic"
    if ($cluster.brokerServer.'enjoy-rent-broker'.'0'.brokerActive -ne 'true' -or
        $route.brokerDatas.Count -ne 1 -or $route.brokerDatas[0].cluster -cne 'EnjoyRentCluster' -or
        $route.brokerDatas[0].brokerName -cne 'enjoy-rent-broker' -or
        $route.brokerDatas[0].brokerAddrs.'0' -ne '127.0.0.1:10911') {
        throw "Unexpected local MQ route for $Topic"
    }
}

function Invoke-MqTestMaven([string]$Suite, [string[]]$Options = @(), [string]$Goal = 'test') {
    # Credentials stay in the local configuration file. Never forward them as -D arguments.
    & mvn.cmd -B -ntp -f backend/pom.xml "-Dtest=$Suite" '-Dtest.mq.broker=127.0.0.1:10911' `
        '-Dtest.mq.namesrv=127.0.0.1:9876' '-Dtest.mysql.host=127.0.0.1' '-Dtest.redis.host=127.0.0.1' @Options $Goal
    if ($LASTEXITCODE -ne 0) { throw "$Suite failed (exit $LASTEXITCODE)" }
}

function Invoke-TestMqAdmin([string[]]$Arguments) {
    $lines = Invoke-DevCompose exec -T broker sh mqadmin @Arguments -n namesrv:9876 2>&1
    if ($lines -match 'SubCommandException|command failed|The sub command .* not exist') {
        throw "mqadmin $($Arguments[0]) failed"
    }
    return $lines
}

function Get-MqCheckpoint([ValidateSet('subscriptionGroup','consumerOffset','topics')][string]$Name) {
    # A broker checkpoint can disappear briefly between replacing the previous
    # file and publishing the next. Never accept a missing or partial snapshot.
    $table = @{ subscriptionGroup='subscriptionGroupTable'; consumerOffset='offsetTable'; topics='topicConfigTable' }[$Name]
    for ($attempt = 1; $attempt -le 6; $attempt++) {
        try {
            $raw = (Invoke-DevCompose exec -T broker cat "/home/rocketmq/store/config/$Name.json" 2>$null) -join "`n"
            $state = ConvertFrom-Json -InputObject $raw -ErrorAction Stop
            if ($null -eq $state.dataVersion -or $state.$table -isnot [pscustomobject]) {
                throw 'Invalid Broker checkpoint'
            }
            return $raw
        } catch {
            if ($attempt -eq 6) { throw "Could not read a complete Broker checkpoint for $Name." }
            Start-Sleep -Milliseconds 300
        }
    }
}

function Assert-NoMqTestGroups([string]$Prefix, [switch]$RetryCleanup) {
    # Check the current files only, not the previous checkpoint retained by RocketMQ.
    $attempts = 0
    $cleanSince = $null
    do {
        $records = @((Get-MqCheckpoint 'subscriptionGroup'), (Get-MqCheckpoint 'consumerOffset'))
        if (-not ($records -match [regex]::Escape($Prefix))) {
            if (-not $RetryCleanup) { return }
            if ($null -eq $cleanSince) { $cleanSince = [datetime]::UtcNow }
            if ([datetime]::UtcNow -ge $cleanSince.AddSeconds(20)) { return }
            Start-Sleep -Seconds 4
            continue
        }
        $cleanSince = $null
        if (-not $RetryCleanup -or $attempts -ge 3 -or $Prefix -cnotmatch '^enjoy-rent-accept-[0-9a-f]{16}$') { break }
        # An outstanding long poll can register a just-deleted subscription again.
        # Revoke only this run's exact names still present in the checkpoint.
        foreach ($group in "$Prefix-inbox", "$Prefix-consumer") {
            if ($records -match [regex]::Escape($group)) {
                Invoke-TestMqAdmin @('deleteSubGroup','-b','127.0.0.1:10911','-g',$group,'-r','true') | Write-Output
            }
        }
        $attempts++
        Start-Sleep -Seconds 2
    } while ($true)
    throw "Broker still has consumer group or offset records under $Prefix"
}

function Assert-MqTestRemoved([string]$Prefix) {
    Assert-NoMqTestGroups $Prefix -RetryCleanup
    $pattern = [regex]::Escape($Prefix)
    $groups = @(Get-CurrentMqGroups | Where-Object { $_.group -match $pattern })
    $routes = (Get-MqDashboardResult 'topic/list.query').topicList
    $topics = Get-MqCheckpoint 'topics'
    if ($groups.Count -or ($routes -match $pattern) -or ($topics -match $pattern)) {
        throw "MQ test records still exist under $Prefix"
    }
    Write-Host "BOOKING_MQ_TEST_RESOURCES_REMOVED=true PREFIX=$Prefix"
}

function Remove-MqAdminTestNamespace([string]$Prefix, [string[]]$Topics) {
    $groups = @(($Prefix + '-consumer'), ($Prefix + '-inbox'))
    $known = @(Invoke-TestMqAdmin @('topicList') | ForEach-Object { "$_".Trim() })
    foreach ($group in $groups) { $Topics += @("%RETRY%$group", "%DLQ%$group") }
    $errors = [System.Collections.Generic.List[string]]::new()
    foreach ($topic in $Topics) {
        if ($known -ccontains $topic) {
            try { Invoke-TestMqAdmin @('deleteTopic','-c','EnjoyRentCluster','-t',$topic) | Out-Host }
            catch { $errors.Add($_.Exception.Message) }
        }
    }
    foreach ($group in $groups) {
        try { Invoke-TestMqAdmin @('deleteSubGroup','-c','EnjoyRentCluster','-g',$group,'-r','true') | Out-Host }
        catch { $errors.Add($_.Exception.Message) }
    }
    if ($errors.Count) { throw ($errors -join [Environment]::NewLine) }
    if (@(Invoke-TestMqAdmin @('topicList')) -match [regex]::Escape($Prefix)) { throw "Remaining MQ routes for $Prefix" }
}

function Invoke-IsolatedMqTest([scriptblock]$Run, [switch]$UseBrokerApi) {
    Use-DevJava
    $prefix = 'enjoy-rent-accept-' + [Guid]::NewGuid().ToString('N').Substring(0,16)
    $previous = $env:WORKFLOW_TEST_TOPIC
    $created = [System.Collections.Generic.List[string]]::new()
    Push-Location -LiteralPath $DevRoot
    try {
        Assert-DevDockerTarget
        $services = Invoke-DevCompose ps --format '{{.Service}}|{{.State}}|{{.Health}}'
        foreach ($service in 'namesrv','broker','dashboard') {
            if (-not ($services -match "^$service\|running\|healthy$")) { throw "Unhealthy local $service" }
        }
        Assert-MqDashboardRoute 'enjoy-rent-booking-events'
        Assert-NoMqTestGroups $prefix
        $env:WORKFLOW_TEST_TOPIC = $prefix
        Write-Host "MQ_TEST_PREFIX=$prefix"
        if ($UseBrokerApi) {
            Invoke-MqTestMaven 'BookingMqNamespaceIT' @('-Dbooking.test.namespace=prepare')
            $created.Add($prefix)
        } else {
            if (@(Invoke-TestMqAdmin @('topicList')) -match [regex]::Escape($prefix)) { throw 'MQ namespace already exists.' }
            foreach ($topic in @($prefix, ($prefix + '-notice'))) {
                $kind = if ($topic -ceq $prefix) { 'DELAY' } else { 'NORMAL' }
                $created.Add($topic)
                $log = Invoke-TestMqAdmin @('updateTopic','-b','127.0.0.1:10911','-t',$topic,'-a',"+message.type=$kind",'-r','1','-w','1')
                if (-not ($log -match 'create topic .*success')) { throw "Could not create $topic" }
            }
        }
        Assert-MqDashboardRoute $prefix
        Assert-MqDashboardRoute "$prefix-notice"
        & $Run $prefix
    } finally {
        try {
            if ($created.Count -gt 0) {
                if ($UseBrokerApi) {
                    Invoke-MqTestMaven 'BookingMqNamespaceIT' @('-Dbooking.test.namespace=clean') 'surefire:test'
                } else {
                    Remove-MqAdminTestNamespace $prefix $created.ToArray()
                }
                Assert-MqTestRemoved $prefix
            }
        } finally {
            [Environment]::SetEnvironmentVariable('WORKFLOW_TEST_TOPIC', $previous, 'Process')
            Pop-Location
        }
    }
}
