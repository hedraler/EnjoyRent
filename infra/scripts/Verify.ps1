#Requires -Version 5.1
[CmdletBinding()]
param(
    [switch]$IncludeDatabase,
    [switch]$WithBrowser,
    [switch]$WithLive,
    [ValidateSet('All','Backend','Frontend')][string]$Stage = 'All'
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
$runId = (Get-Date -Format 'yyyyMMdd-HHmmss-fff')
$verification = Join-Path $DevState "verify-$runId"
[void][IO.Directory]::CreateDirectory($verification)
$report = [Collections.Generic.List[object]]::new()
$completed = $false
$originalRedisTestPort = $env:REDIS_TEST_PORT
$originalNoColor = $env:NO_COLOR
$secretValues = @()
$javaArgs = @('-B','-ntp','-f','backend/pom.xml')
$frontendOnly = $Stage -eq 'Frontend'
$backendOnly = $Stage -eq 'Backend'
if ($WithLive -and $Stage -ne 'All') { throw '-WithLive verifies both backend and frontend. Use the default -Stage All.' }
if ($WithBrowser -and $backendOnly) { throw '-WithBrowser requires a frontend stage.' }
if ($WithLive) { $IncludeDatabase = $true }

function Save-VerifyReport {
    $file = Join-Path $verification 'summary.json'
    $summary = [ordered]@{ formatVersion=4; run=$runId; stage=$Stage; database=[bool]$IncludeDatabase; browser=[bool]$WithBrowser; live=[bool]$WithLive; completed=$completed; steps=@($report.ToArray()) }
    [IO.File]::WriteAllText($file, ($summary | ConvertTo-Json -Depth 6), [Text.UTF8Encoding]::new($false))
}

function Invoke-VerifyStep([string]$Name,[string]$Directory,[string]$Executable,[string[]]$Arguments) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $log = Join-Path $verification "$Name.log"
    $output = [IO.StreamWriter]::new($log,$false,[Text.UTF8Encoding]::new($false))
    $output.AutoFlush = $true
    $step = [ordered]@{ name=$Name; exitCode=-1; verified=$false; seconds=0; log="$Name.log" }
    $report.Add($step)
    Save-VerifyReport
    Write-Host "Starting $Name"
    Push-Location -LiteralPath (Join-Path $DevRoot $Directory)
    try {
        # The host can also put its bundled Node on PATH. Use only the first executable.
        $program = Get-Command $Executable -CommandType Application -ErrorAction Stop | Select-Object -First 1 -ExpandProperty Source
        # Windows PowerShell 5.1 wraps native stderr in ErrorRecord, including ordinary progress.
        # Capture both streams and use the native exit code for success or failure.
        $ErrorActionPreference = 'Continue'
        & $program @Arguments 2>&1 | ForEach-Object {
            $line = "$_" -replace '\x1B\[[0-9;]*[mK]', ''
            if ($line -match '(?i)(?:accessToken|refreshToken|Authorization:|Bearer\s+|password\s*[:=]|BEGIN .*PRIVATE KEY|eyJ[\w-]+\.[\w-]+\.)') {
                $line = '[credential-related output omitted]'
            } else {
                foreach ($secret in $secretValues) { if ($secret -and $line.Contains($secret)) { $line=$line.Replace($secret,'[redacted]') } }
            }
            $output.WriteLine($line)
            if ($line -match 'BUILD (SUCCESS|FAILURE)|Tests run: .*Skipped: [0-9]+$|^\s*[0-9]+ (passed|failed)|^\s*Tests\s+\d+|^Ran [0-9]+ tests|^Measurements |^\[ERROR\]') {
                Write-Host $line
            }
        }
        $step.exitCode = $LASTEXITCODE
        $ErrorActionPreference = 'Stop'
    } finally {
        $output.Dispose()
        Pop-Location
        $step.seconds = [Math]::Round($watch.Elapsed.TotalSeconds,2)
        Save-VerifyReport
    }
    if ($step.exitCode -ne 0) { throw "$Name failed with exit $($step.exitCode). See $log" }
    $contents = [IO.File]::ReadAllText($log,[Text.Encoding]::UTF8)
    if ($Name -like '*-live-*' -and $contents -match '(?im)\b(?:ws|http) proxy(?: socket)? error:') {
        throw "A local API or WebSocket proxy reported an error. See $log"
    }
    if ($Executable -eq 'mvn.cmd') {
        $totals = [regex]::Matches($contents, 'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)(?=\s*(?:\r?\n|$))')
        if (!$totals.Count) { throw "Missing Maven test totals. See $log" }
        $counts = $totals[$totals.Count-1].Groups
        $step.tests=[int]$counts[1].Value
        $step.failures=[int]$counts[2].Value
        $step.errors=[int]$counts[3].Value
        $step.skipped=[int]$counts[4].Value
        if ($step.tests -eq 0 -or $step.errors -or $step.failures) { throw "Invalid Maven test totals. See $log" }
        $expected = @()
        foreach ($argument in $Arguments) {
            if ($argument -notlike '-Dtest=*') { continue }
            foreach ($suite in ($argument.Substring(7) -split ',')) {
                if ($suite -eq '*Test') {
                    $expected += @(Get-ChildItem -LiteralPath (Join-Path $DevRoot 'backend/src/test/java') -Recurse -File -Filter '*Test.java' | Select-Object -ExpandProperty BaseName)
                } else { $expected += $suite }
            }
        }
        $executed = [regex]::Matches($contents, 'Tests run: ([1-9]\d*), Failures: 0, Errors: 0, Skipped: (\d+), .* -- in [\w.]+\.([\w$]+)\b')
        $step.classes = @($executed | ForEach-Object { $_.Groups[3].Value })
        $step.skippedClasses = @($executed | Where-Object { [int]$_.Groups[2].Value -gt 0 } | ForEach-Object { $_.Groups[3].Value })
        $missing = @($expected | Where-Object { $_ -notin $step.classes })
        if (!$expected.Count -or $missing.Count) { throw "Missing test class results: $($missing -join ','). See $log" }
        if ($step.skipped -and ($step.skipped -ne 1 -or 'LocalFileStorageTest' -notin $step.skippedClasses)) {
            throw "Unexpected skipped tests: $($step.skippedClasses -join ','). See $log"
        }
        $step.passed = $step.tests - $step.skipped
        if ($Name -eq 'isolated-http-edge') {
            if ($contents -notmatch '(?m)^CROSS_ROLE FINISHED ([1-9]\d*) steps ([1-9]\d*) API responses 0 errors\s*$') {
                throw "Missing successful cross-role browser result. See $log"
            }
            $step.crossRoleSteps = [int]$Matches[1]
            $step.crossRoleResponses = [int]$Matches[2]
            $step.crossRoleCheckpoints = [regex]::Matches($contents, '(?m)^CROSS_ROLE CHECK ').Count
            if ($step.crossRoleSteps -lt 35 -or $step.crossRoleCheckpoints -lt 11 -or
                $contents -notmatch '(?m)^CROSS_ROLE CHECK disputed\s*$' -or
                $contents -notmatch '(?m)^CROSS_ROLE CHECK complete\s*$') {
                throw "Cross-role dispute or reconciliation coverage is incomplete. See $log"
            }
            if ($contents -match '(?m)^CROSS_ROLE RUN ([a-f0-9-]{36})\s*$') {
                $step.crossRoleEvidence = ".local/it-browser/cross-role-$($Matches[1])"
            } else { throw "Missing cross-role evidence directory. See $log" }
        }
    } elseif ($Name -eq 'user-unit') {
        if ($contents -notmatch '(?m)^\s*Tests\s+(\d+) passed\s+\((\d+)\)\s*$' -or $Matches[1] -ne $Matches[2]) {
            throw "Missing or incomplete Vitest total. See $log"
        }
        $step.passed=[int]$Matches[1]
    } elseif ($Name -like '*-mock-edge') {
        if ($contents -notmatch '(?m)^\s*([1-9]\d*) passed\s+\(' -or $contents -match '(?m)^\s*\d+ (flaky|skipped|failed)\b') {
            throw "Missing or incomplete browser total. See $log"
        }
        $step.passed=[int]$Matches[1]
    } elseif ($Name -eq 'user-live-views-and-journeys') {
        $minimum = @{light=250; dark=50; lightDrawers=10; darkDrawers=2; redirects=14; booking=64; community=13}
        foreach ($metric in $minimum.Keys) {
            $results = [regex]::Matches($contents, "(?m)^USER_LIVE $metric ([1-9]\d*) issues 0\s*$")
            if ($results.Count -ne 1) {
                throw "Incomplete live user result for $metric. See $log"
            }
            $step[$metric] = [int]$results[0].Groups[1].Value
            if ($step[$metric] -lt $minimum[$metric]) { throw "Insufficient live user coverage: $metric. See $log" }
            if ($metric -like '*Drawers' -and $step[$metric] -ne $minimum[$metric]) {
                throw "Unexpected partnership drawer count: $metric. See $log"
            }
        }
    } elseif ($Name -eq 'admin-live-views') {
        if ($contents -notmatch '(?m)^Measurements .* checks ([1-9]\d*) issues 0\b') { throw "Incomplete live admin views. See $log" }
        $step.views = [int]$Matches[1]
        if ($step.views -lt 100) { throw "Incomplete admin viewport coverage. See $log" }
    } elseif ($Name -eq 'admin-live-decisions') {
        if ($contents -notmatch ' ([1-9]\d*) checks 0 errors PASS') { throw "Incomplete admin decisions. See $log" }
        $step.checks = [int]$Matches[1]
        $rooms = '(?m)^ADMIN_ROOMS bookings 2 cancelled 2 unpaid 2 widths 320 390\s*$'
        if ($step.checks -lt 30 -or [regex]::Matches($contents, $rooms).Count -ne 1) {
            throw "Incomplete admin decision or room booking coverage. See $log"
        }
        $step.roomBookings = 2
    } elseif ($Name -eq 'session-live-tabs') {
        if ($contents -match '(?im)^SESSION_ERROR ') {
            throw "A session error occurred during the two-tab test. See $log"
        }
        foreach ($clientName in 'user','admin') {
            $pattern = "(?m)^SESSION_LIVE $clientName logout 200 previous 401 current 200 preserved cleaned 401 issues 0\s*$"
            if ([regex]::Matches($contents, $pattern).Count -ne 1) {
                throw "Incomplete $clientName login handover result. See $log"
            }
            $queuedPattern = "(?m)^SESSION_QUEUE $clientName requests 0 previous 200 current 200 preserved cleaned 401 issues 0\s*$"
            if ([regex]::Matches($contents, $queuedPattern).Count -ne 1) {
                throw "Incomplete $clientName queued logout result. See $log"
            }
            $closePattern = "(?m)^SESSION_CLOSE $clientName logout 200 previous 200 current 401 tabs 2 issues 0\s*$"
            if ([regex]::Matches($contents, $closePattern).Count -ne 1) {
                throw "Incomplete $clientName two-tab logout result. See $log"
            }
        }
        $socketPattern = '(?m)^SESSION_SOCKET user opened 6 authenticated 6 closed 6 issues 0\s*$'
        if ([regex]::Matches($contents, '(?m)^SESSION_SOCKET ').Count -ne 1 -or $contents -notmatch $socketPattern) {
            throw "Incomplete WebSocket authentication or closure results. See $log"
        }
        $step.passed = 2
        $step.queued = 2
        $step.loggedOut = 2
        $step.sockets = 6
    } elseif ($Name -eq 'windows-process-isolation') {
        if ($contents -notmatch 'Docker target mock checks passed\.' -or $contents -notmatch 'Child environment isolation checks passed\.' -or
            $contents -notmatch 'Local npm cache checks passed\.' -or $contents -notmatch 'Application permit checks passed\.' -or
            $contents -notmatch 'Broker checkpoint mock checks passed\.') {
            throw "Missing Docker or local process isolation results. See $log"
        }
    } elseif ($Name -like '*-offline') {
        if ($contents -notmatch 'Ran ([1-9]\d*) tests') { throw "Missing offline test count. See $log" }
        $step.tests=[int]$Matches[1]
        if ($contents -notmatch '(?m)^OK\s*$') { throw "Incomplete offline tests. See $log" }
    }
    $step.verified = $true
    Save-VerifyReport
    Write-Host "Completed $Name ($($step.seconds)s)"
}

Push-Location -LiteralPath $DevRoot
try {
    Write-Host "Verification results: $verification"
    [Environment]::SetEnvironmentVariable('NO_COLOR',[NullString]::Value,'Process')
    if (Test-Path -LiteralPath $DevEnv) {
        $cfg = Get-DevConfig
        foreach ($key in $cfg.Keys) {
            if ($key -match '(PASSWORD|_KEY|_SECRET|_TOKEN)$' -and $cfg[$key]) { $secretValues += $cfg[$key] }
        }
    }
    if (-not $frontendOnly) {
        Use-DevJava
        # All *Test classes include the former web, auth, file, cache and wallet allow-list.
        # Only explicit, non-HTTP database suites are added to the standard package run.
        $suites = @('*Test')
        if ($IncludeDatabase) {
            if (-not $cfg -or !$cfg.MYSQL_TEST_PASSWORD -or $cfg.MYSQL_TEST_USER -in @('root',$cfg.MYSQL_USER)) {
                throw 'Initialize independent local MySQL test credentials with Start-Dev.ps1 first.'
            }
            if ($cfg.MYSQL_PORT -notmatch '^\d{4,5}$' -or $cfg.REDIS_TEST_PORT -notmatch '^\d{4,5}$') { throw 'Invalid local test ports.' }
            $env:REDIS_TEST_PORT = $cfg.REDIS_TEST_PORT
            $javaArgs += @('-Dtest.mysql.host=127.0.0.1',"-Dtest.mysql.port=$($cfg.MYSQL_PORT)",
                '-Dtest.redis.host=127.0.0.1',"-Dtest.redis.port=$($cfg.REDIS_TEST_PORT)")
            $suites += @('FilePersistenceIT','OwnerCatalogPersistenceIT','PropertyPostPersistenceIT','WalletPersistenceIT',
                'WorkflowPersistenceIT','CreatorRoleMigrationIT','DepositEntryMigrationIT','ContractPersistenceIT',
                'PostCommentPersistenceIT','BookingDeliveryPersistenceIT','PostSharePersistenceIT','UserHomePersistenceIT',
                'CreatorDiscoveryPersistenceIT','CouponMigrationIT','ConversationMigrationIT','CaseNoticeBackfillIT',
                'PromotionEligibilityIT','BookingJobsPersistenceIT')
            & "$PSScriptRoot/Check-Database.ps1" -TestDatabase
            $python = Get-DevPython
            $shell = (Get-Process -Id $PID).Path
            Invoke-VerifyStep 'windows-process-isolation' '.' $shell @('-NoProfile','-NonInteractive','-File','infra/scripts/Test-DockerTargetOffline.ps1')
            Invoke-VerifyStep 'database-offline' '.' $python @('-X','utf8','-B','-m','unittest','discover','-s','infra/scripts/database','-v')
            Invoke-VerifyStep 'permit-offline' '.' $python @('-X','utf8','-B','-m','unittest','discover','-s','infra/scripts','-p','test_dev_redis_permit.py','-v')
        }
        Invoke-VerifyStep 'backend-package' '.' 'mvn.cmd' ($javaArgs + @("-Dtest=$($suites -join ',')",'package'))
    }
    if (-not $backendOnly) {
        foreach ($client in 'user','admin') {
            $folder = "frontend-$client"
            if (-not (Test-Path -LiteralPath "$folder/node_modules/vite/bin/vite.js")) {
                Invoke-VerifyStep "$client-install" $folder 'npm.cmd' (Get-DevNpmInstallArguments)
            }
            if ($client -eq 'user') { Invoke-VerifyStep 'user-unit' $folder 'npm.cmd' @('run','test') }
            Invoke-VerifyStep "$client-build" $folder 'npm.cmd' @('run','build')
            if ($WithBrowser) { Invoke-VerifyStep "$client-mock-edge" $folder 'npm.cmd' @('run','test:e2e') }
        }
    }
    if ($WithLive) {
        & "$PSScriptRoot/Check-Infra.ps1" -IncludeApplications -WithTestBackend
        $live = @('AuthLiveIT','AdminOperationsLiveIT','OwnerCatalogLiveIT','WalletLiveIT','CrossRoleJourneyLiveIT',
            'RedisLoginSessionStoreIT','CouponIssuanceIT','HomeRankStoreIT','OrdersDesktopLiveIT','PersonalProfileHttpIT',
            'CreatorContentAvailabilityLiveIT','CreatorEnrollmentLiveIT','CrossRoleBrowserLiveIT')
        Invoke-VerifyStep 'isolated-http-edge' '.' 'mvn.cmd' ($javaArgs + @("-Dtest=$($live -join ',')",
            '-Dcreator.browser=true','-Dcreator.content.browser=true','-Dtest.profile.browser=true','test'))
        Invoke-VerifyStep 'user-live-views-and-journeys' 'frontend-user' 'node.exe' @('e2e/windows-suite.mjs')
        Invoke-VerifyStep 'admin-live-views' 'frontend-admin' 'node.exe' @('e2e/windows-admin-live.mjs')
        Invoke-VerifyStep 'admin-live-decisions' 'frontend-admin' 'node.exe' @('e2e/windows-admin-actions.mjs')
        Invoke-VerifyStep 'session-live-tabs' 'frontend-user' 'node.exe' @('e2e/windows-session-live.mjs')
    }
    $completed = $true
    Save-VerifyReport
    Write-Host "Verification complete: $verification/summary.json"
} finally {
    if ($null -eq $originalRedisTestPort) { [Environment]::SetEnvironmentVariable('REDIS_TEST_PORT',[NullString]::Value,'Process') }
    else { $env:REDIS_TEST_PORT=$originalRedisTestPort }
    if ($null -eq $originalNoColor) { [Environment]::SetEnvironmentVariable('NO_COLOR',[NullString]::Value,'Process') }
    else { $env:NO_COLOR=$originalNoColor }
    Pop-Location
}
