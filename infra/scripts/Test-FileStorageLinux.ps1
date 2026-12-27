#Requires -Version 5.1
# Extra POSIX coverage when Windows cannot create symbolic links.
[CmdletBinding()]
param([switch]$LegacyModule)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Common.ps1"
Use-DevJava
$target = if ($LegacyModule) { 'backend/legacy/target' } else { 'backend/enjoy-user/target' }
$report = Join-Path (Join-Path $DevRoot $target) 'surefire-reports/TEST-com.enjoyrent.infrastructure.file.LocalFileStorageTest.xml'
if (!(Test-Path -LiteralPath $report)) { throw 'Run Maven test first, including LocalFileStorageTest.' }
Assert-DevDockerTarget
$source = Join-Path $DevRoot $target
$DevState = Join-Path $DevRoot '.local/ms-261218'
$testRoot = 'com/enjoyrent/infrastructure/file'
$staging = Join-Path $DevState ('posix-storage-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$lib = Join-Path $staging 'lib'
$classRoot = Join-Path $staging $testRoot
foreach ($dir in $lib, "$classRoot/storage", "$classRoot/config") {
    [void][IO.Directory]::CreateDirectory($dir)
}
# Mount only compiled local storage classes and their test libraries, never the checkout.
$xml = [xml][IO.File]::ReadAllText($report)
$cp = ($xml.testsuite.properties.property | Where-Object { $_.name -eq 'java.class.path' }).value -split ';'
foreach ($file in $cp) {
    $leaf = [IO.Path]::GetFileName($file)
    if ($leaf -match '^(junit-(platform-(engine|commons)|jupiter-(api|engine))|apiguardian-api|opentest4j|assertj-core|spring-(core|context|boot)|commons-logging|jspecify)-[0-9].*\.jar$') {
        Copy-Item -LiteralPath $file -Destination $lib
        if ($leaf -match '^junit-platform-engine-(.+)\.jar$') {
            $version = $Matches[1]
            $platform = (Get-Item -LiteralPath $file).Directory.Parent.Parent.FullName
            Copy-Item -LiteralPath "$platform/junit-platform-launcher/$version/junit-platform-launcher-$version.jar" -Destination $lib
        }
    }
}
Copy-Item -LiteralPath "$source/test-classes/$testRoot/LocalFileStorageTest.class" -Destination $classRoot
Copy-Item -LiteralPath "$source/classes/$testRoot/config/FileStorageProperties.class" -Destination "$classRoot/config"
Get-ChildItem -LiteralPath "$source/classes/$testRoot/storage" -Filter '*FileStorage*.class' |
    ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination "$classRoot/storage" }
$java = @"
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import java.io.PrintWriter;

public class StorageCheck {
  public static void main(String[] args) {
    var test = DiscoverySelectors.selectClass("com.enjoyrent.infrastructure.file.LocalFileStorageTest");
    var request = LauncherDiscoveryRequestBuilder.request().selectors(test).build();
    var results = new SummaryGeneratingListener();
    LauncherFactory.create().execute(request,results);
    var report = results.getSummary();
    var out = new PrintWriter(System.out, true);
    report.printTo(out);
    report.printFailuresTo(out);
    if (report.getTestsFoundCount() < 4 || report.getTestsSucceededCount() != report.getTestsFoundCount()
        || report.getTotalFailureCount() != 0) throw new AssertionError("Every test must execute successfully");
  }
}
"@
[IO.File]::WriteAllText("$staging/StorageCheck.java", $java, [Text.UTF8Encoding]::new($false))
& javac.exe '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' --release 21 -encoding UTF-8 -proc:none -classpath "$lib/*" -d $staging "$staging/StorageCheck.java"
if ($LASTEXITCODE -ne 0) { throw 'JUnit launcher compilation failed.' }
& docker.exe --context desktop-linux run --rm --pull never --network none --read-only --cap-drop ALL --security-opt no-new-privileges --user 65534:65534 --memory 256m --cpus 2 --tmpfs '/tmp:rw,noexec,nosuid,nodev,size=32m,mode=1777' --mount "type=bind,source=$staging,target=/suite,readonly" --entrypoint java eclipse-temurin:21-jre-jammy -cp '/suite:/suite/lib/*' StorageCheck
if ($LASTEXITCODE -ne 0) { throw 'POSIX file storage tests failed or a test was skipped.' }
Write-Host 'Original JUnit tests passed, including the symbolic link case.'
