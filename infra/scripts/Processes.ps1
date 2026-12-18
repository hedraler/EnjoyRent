# Track only this checkout's children. Both the command line and creation time must match before stop.
. "$PSScriptRoot/Common.ps1"
[void][IO.Directory]::CreateDirectory($DevState)

function Get-DevProcess([string]$Name) {
    $file = Join-Path $DevState "$Name.process.json"
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { return }
    $record = Get-Content -LiteralPath $file -Raw -Encoding UTF8 | ConvertFrom-Json
    $process = Get-Process -Id ([int]$record.pid) -ErrorAction SilentlyContinue
    # Get-Process may round the start time to milliseconds on Windows.
    if (-not $process -or [Math]::Abs($process.StartTime.ToUniversalTime().Ticks - [long]$record.started) -gt 10000) { return }
    $command = (Get-CimInstance Win32_Process -Filter "ProcessId = $($process.Id)").CommandLine
    $entry = switch ($Name) {
        'backend' { Join-Path $DevState 'backend.jar' }
        'backend-test' { Join-Path $DevState 'backend-test.jar' }
        'user' { Join-Path $DevRoot 'frontend-user/node_modules/vite/bin/vite.js' }
        'assistant-user-test' { Join-Path $DevRoot 'frontend-user/node_modules/vite/bin/vite.js' }
        { $_ -in @('assistant-test','assistant') } { Join-Path (Split-Path $DevRoot -Parent) 'rent-agent/run_enjoy.py' }
        'admin' { Join-Path $DevRoot 'frontend-admin/node_modules/vite/bin/vite.js' }
        default { throw 'Unknown local service' }
    }
    if (-not $command -or -not $command.Contains($entry) -or $process.Path -ne $record.executable) {
        throw "Unrecognized $Name process. It has not been stopped."
    }
    return $process
}

function Stop-DevProcess([string]$Name) {
    $process = Get-DevProcess $Name
    if ($process) {
        Stop-Process -InputObject $process -Force -ErrorAction Stop
        if (-not $process.WaitForExit(15000)) { throw "Timeout stopping $Name" }
        Write-Host "Stopped $Name"
    }
}

function Assert-DevPortFree([int]$Port) {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,$Port)
    try { $listener.ExclusiveAddressUse = $true; $listener.Start() }
    catch { throw "127.0.0.1:$Port is in use. No unrelated service was stopped." }
    finally { $listener.Stop() }
}

function Get-DevChildSettings([hashtable]$Settings) {
    # Isolate only this child. A previous shell may still contain another Spring
    # profile, direct datasource settings, channel names or JVM property overrides.
    $child = @{}
    foreach ($key in [Environment]::GetEnvironmentVariables('Process').Keys) {
        if ($key -match '^(?:SPRING|APP|SERVER|MANAGEMENT|MYSQL|REDIS|ROCKETMQ|DEMO|JWT|AMAP|AUTH|WS|PROPERTY|BOOKING|BUSINESS_CACHE|CACHE_MASTER|FILE_STORAGE|OWNER_IDENTITY|CHAT|COUPON|PHASE3|PHASE4|HOME_LOOKUP|HOME_SEARCH|WORKFLOW|SOCIAL_EVENTS|POST_EVENTS|CONVERSATION_EVENTS|WORKSPACE_EVENTS)_' -or
            $key -in @('JDK_JAVA_OPTIONS','JAVA_TOOL_OPTIONS','_JAVA_OPTIONS')) {
            $child[$key] = $null
        }
    }
    foreach ($key in $Settings.Keys) { $child[$key] = $Settings[$key] }
    return $child
}

function Start-DevProcess([string]$Name, [string]$Executable, [string[]]$Arguments,
                          [string]$Directory, [hashtable]$Settings) {
    $previous = @{}
    $Settings = Get-DevChildSettings $Settings
    # Keep process-specific credentials out of the command line and out of Vite's environment.
    try {
        foreach ($key in $Settings.Keys) {
            $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
            Set-DevProcessVariable $key $Settings[$key]
        }
        $stamp = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
        $outFile = Join-Path $DevState "$Name-$stamp.log"
        $proc = Start-Process -FilePath $Executable -WorkingDirectory $Directory -ArgumentList $Arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput $outFile -RedirectStandardError "$outFile.err"
        $record = [ordered]@{pid=$proc.Id; started=$proc.StartTime.ToUniversalTime().Ticks.ToString(); executable=$Executable; log=$outFile}
        [IO.File]::WriteAllText((Join-Path $DevState "$Name.process.json"), ($record | ConvertTo-Json),[Text.UTF8Encoding]::new($false))
        return $proc
    } finally {
        foreach ($key in $previous.Keys) { Set-DevProcessVariable $key $previous[$key] }
    }
}

function Wait-DevService([Diagnostics.Process]$Process, [string]$Name, [string]$Url, [int]$Seconds = 120) {
    $until = [DateTime]::UtcNow.AddSeconds($Seconds)
    do {
        if ($Process.HasExited) { break }
        try {
            $result = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 4
            if ($result.StatusCode -eq 200) {
                if ($Name -like 'backend*') {
                    $content = $result.Content
                    if ($content -is [byte[]]) { $content = [Text.Encoding]::UTF8.GetString($content) }
                    $health = $content | ConvertFrom-Json
                    if (-not (Test-DevBackendHealth $health)) {
                        throw 'Waiting for MySQL, Redis and the current application permit'
                    }
                }
                Write-Host "$Name ready at $Url"
                return
            }
        } catch { }
        Start-Sleep -Milliseconds 700
    } while ([DateTime]::UtcNow -lt $until)
    $hint = if ($Name -like 'backend*') { ' Check db, redis and cachePermit. Verify topology before renewing a retired permit.' } else { '' }
    throw "$Name failed its readiness check.$hint See $DevState/$Name.process.json for its log path."
}
