param([switch]$IncludeDatabase)
$ErrorActionPreference = 'Stop'
$taskRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$taskTests = @('AuthWebTest','JwtConfigTest','ImageUploadValidatorTest','LocalFileStorageTest','FileServiceTest','OwnerIdentityHasherTest','OwnerCatalogWebTest','PropertyPostWebTest','SocialWebTest','UserHubWebTest','SupportMessageTransactionTest','WalletSimulationPolicyTest','WalletWebTest','WorkflowWebTest','GeolocationServiceTest','ContractWebTest')
$taskTests += 'PostCommentWebTest'
$taskTests += 'BookingOutboxAdminWebTest'
$taskTests += 'PostShareWebTest'
$taskTests += 'UserHomeWebTest'
$taskTests += 'CreatorWorkspaceWebTest'
$taskTests += @('BusinessCacheTest','PublicCacheRepairTest','VersionedCacheFallbackTest')
if ($IncludeDatabase) { $taskTests += @('FilePersistenceIT','OwnerCatalogPersistenceIT','PropertyPostPersistenceIT','WalletPersistenceIT','WorkflowPersistenceIT','CreatorRoleMigrationIT','DepositEntryMigrationIT','ContractPersistenceIT') }
if ($IncludeDatabase) { $taskTests += 'PostCommentPersistenceIT' }
if ($IncludeDatabase) { $taskTests += 'BookingDeliveryPersistenceIT' }
if ($IncludeDatabase) { $taskTests += 'PostSharePersistenceIT' }
if ($IncludeDatabase) { $taskTests += 'UserHomePersistenceIT' }
Push-Location -LiteralPath $taskRoot
try {
    # 显式白名单排除所有会启动真实HTTP服务器的LiveIT。
    & mvn -f backend/pom.xml "-Dtest=$($taskTests -join ',')" package
    if ($LASTEXITCODE -ne 0) { throw '后端验证失败' }
    Push-Location -LiteralPath (Join-Path $taskRoot 'frontend-user')
    try {
        & npm run test
        if ($LASTEXITCODE -ne 0) { throw '前端单元测试失败' }
        & npm run build
        if ($LASTEXITCODE -ne 0) { throw '前端类型检查或构建失败' }
    } finally { Pop-Location }
    Push-Location -LiteralPath (Join-Path $taskRoot 'frontend-admin')
    try {
        & npm run build
        if ($LASTEXITCODE -ne 0) { throw '管理端构建失败' }
    } finally { Pop-Location }
} finally { Pop-Location }
