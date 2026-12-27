#Requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Position=0)][ValidateSet('Start','Stop','Restart','Switch','Check','Status','Preflight',
        'Build','Archive','Rollback','Migrate','Verify','MailCheck','Infra','ColdCheck','InfraCheck','InfraStop',
        'Backend','UnitStart','UnitRestart','UnitStop','TargetCheck','TargetPin','PgPilot','CloudPilot')][string]$Action = 'Start',
    [ValidateSet('dev','test')][string]$Environment = 'dev',
    [ValidateSet('local','smtp')][string]$MailMode = 'local',
    [string]$Release,
    [ValidateSet('java','legacy','storage','database','agentmysql','agent-ui','offline','agent','frontend','browser','live','contracts','journeys','roles','user-live','admin-live','admin-actions','session-live','cache','cache-lock','cache-http','cache-payment','redis-auth','topology','topology-java','booking-mq','booking-http','broker')]
    [string[]]$Suite = @('java','legacy','storage','database','agentmysql','offline','agent','browser','live'),
    [switch]$SkipBuild,
    [ValidateSet('gateway','user','property','trade','promotion','message','search','wallet','agent','mailbox','web','admin')]
    [string[]]$Unit,
    [switch]$Restart,
    [switch]$WithApplications,
    [switch]$SkipDatabase,
    [switch]$KeepInfra
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
$homeFolder = Join-Path $DevRoot 'infra/micro'
$deploymentRoot = Join-Path $DevRoot '.local/ms-261218'
$hasPinnedTargets = (Test-Path -LiteralPath (Join-Path $deploymentRoot "$Environment/runtime-targets.json")) -or
    (Test-Path -LiteralPath (Join-Path $deploymentRoot "runtime-$Environment.sha256"))
$pgPython = if ($hasPinnedTargets -or $Action -in @('PgPilot','CloudPilot','TargetCheck','TargetPin')) {
    Join-Path $DevRoot '.local/pgcloud-venv/Scripts/python.exe'
}
$python = @($env:ENJOY_MS_PYTHON, $pgPython,
    (Join-Path $DevRoot '.local/ms-261218/venv/Scripts/python.exe'),
    (Join-Path $env:USERPROFILE 'AppData/Local/Programs/Python/Python311/python.exe')) |
    Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Leaf) } |
    Select-Object -First 1
if (!$python) { $python = Get-DevPython }
$oldJava = $env:JAVA_HOME
$oldPath = $env:PATH
$oldOptions = $env:MAVEN_OPTS
$oldShell = $env:ER_MS_SHELL
$oldNative = $PSNativeCommandUseErrorActionPreference
$PSNativeCommandUseErrorActionPreference = $false
function Invoke-EnjoyLocalCommand([string]$Entry, [string[]]$Parameters) {
    & $python '-X' 'utf8' '-B' (Join-Path $homeFolder $Entry) @Parameters
    if ($LASTEXITCODE -ne 0) { throw "$Entry failed (exit $LASTEXITCODE)." }
}
try {
    $env:ER_MS_SHELL = (Get-Process -Id $PID).Path
    $target = $Environment.ToLowerInvariant()
    $command = $Action.ToLowerInvariant()
    if ($Unit -and $command -notin @('unitstart','unitstop','unitrestart')) {
        throw 'Use UnitStart, UnitStop or UnitRestart with -Unit.'
    }
    if ($command -in @('pgpilot','cloudpilot')) {
        Use-DevJava
        if (!$SkipBuild) { Invoke-EnjoyLocalCommand 'release_suite.py' @($target,'build') }
        if ($command -eq 'cloudpilot') {
            Invoke-EnjoyLocalCommand 'mysql_cloud_pilot.py' @()
            return
        }
        Invoke-EnjoyLocalCommand 'pg_pilot.py' @('--from-mysql','--java-it','--agent-it','--business','--recovery','--restore')
        return
    }
    if ($command -eq 'mailcheck') { $command = 'mail' }
    if ($command -in @('build','start','switch','restart','rollback','verify','coldcheck','backend','unitstart','unitrestart')) {
        if (($command -ne 'verify') -or ($Suite | Where-Object { $_ -in @('java','legacy','storage','database','cache','cache-lock','cache-http','cache-payment','redis-auth','topology','topology-java','booking-mq','booking-http','broker') })) {
            Use-DevJava
        }
    }
    if ($command -eq 'verify') {
        Invoke-EnjoyLocalCommand 'release_suite.py' (@($target) + @($Suite | ForEach-Object { $_.ToLowerInvariant() }))
        return
    }
    if ($command -eq 'build' -or (!$SkipBuild -and $command -in @('start','switch','restart','backend'))) {
        Invoke-EnjoyLocalCommand 'release_suite.py' @($target,'build')
        if ($command -eq 'build') { return }
    }
    $parameters = @($command, $target, '--mail', $MailMode.ToLowerInvariant())
    if ($Unit) { $parameters += @('--units') + @($Unit | ForEach-Object { $_.ToLowerInvariant() }) }
    if ($Restart) { $parameters += '--restart' }
    if ($WithApplications) { $parameters += '--with-applications' }
    if ($SkipDatabase) { $parameters += '--skip-database' }
    if ($KeepInfra) { $parameters += '--keep-infra' }
    if ($command -eq 'rollback') {
        if (!$Release) { throw 'Pass -Release with the identifier printed by Archive.' }
        $parameters += @('--release',$Release)
    }
    Invoke-EnjoyLocalCommand 'deploy.py' $parameters
} finally {
    Set-DevProcessVariable JAVA_HOME $oldJava
    Set-DevProcessVariable PATH $oldPath
    Set-DevProcessVariable MAVEN_OPTS $oldOptions
    Set-DevProcessVariable ER_MS_SHELL $oldShell
    $PSNativeCommandUseErrorActionPreference = $oldNative
}
