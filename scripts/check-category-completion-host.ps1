param(
    [string]$JavaHome = "$env:USERPROFILE/.jdks/jbr-21.0.11",
    [string[]]$GradleHomes = @('D:/Android/gradle-home', "$env:USERPROFILE/.gradle"),
    [string]$MavenHome = "$env:USERPROFILE/.m2/repository"
)
# Targeted, offline fallback when the Android/OCR Gradle variant is unavailable.
# Runs the production store/read view on Robolectric's native SQLite, not a database mock.
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$temp = Join-Path ([IO.Path]::GetTempPath()) ("category-host-" + [guid]::NewGuid())
$java = Join-Path $JavaHome 'bin/java.exe'
if (!(Test-Path $java)) { throw "JDK 21 missing: $JavaHome" }
$jars = @($GradleHomes | ForEach-Object {
    Get-ChildItem (Join-Path $_ 'caches/modules-2/files-2.1') -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue
} | Where-Object {
    # The standalone compiler must not see mixed Kotlin compiler/runtime versions.
    # Keep the project compiler line (2.0.20); other libraries remain deduplicated by file name.
    ($_.FullName -notlike '*\org.jetbrains.kotlin\*' -or $_.FullName -like '*\2.0.20\*') -and
    $_.FullName -notlike '*\com.android.tools.external.com-intellij\kotlin-compiler\*'
} | Group-Object Name | ForEach-Object { $_.Group[0].FullName })
$compiler = $jars | Where-Object { $_ -match '[/\\]kotlin-compiler-embeddable-2\.0\.20\.jar$' } | Select-Object -First 1
$android = Get-ChildItem $MavenHome -Recurse -Filter 'android-all-instrumented-14-robolectric-10818077-i6.jar' | Select-Object -First 1 -ExpandProperty FullName
$sdkAndroid = Get-ChildItem 'D:/Android/Sdk/platforms' -Recurse -Filter 'android.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match 'android-34' } | Select-Object -First 1 -ExpandProperty FullName
if (!$compiler -or !$android -or !$sdkAndroid -or !($jars | Where-Object { $_ -match '[/\\]robolectric-4\.13\.jar$' })) {
    throw 'Missing cached Kotlin 2.0.20, Robolectric 4.13, or Android 14 instrumented runtime; no downloads are attempted.'
}
function Arg([string]$value) { '"' + $value.Replace('\','/').Replace('"','\"') + '"' }
function SaveArgs([string]$path,[string[]]$values) {
    [IO.File]::WriteAllLines($path,@($values | ForEach-Object { Arg $_ }),[Text.UTF8Encoding]::new($false))
}
try {
    New-Item $temp -ItemType Directory | Out-Null
    # Only the app shell and permission-service lookup are excluded. Neither is exercised here.
    # Fail loudly if a tested path unexpectedly tries to use the excluded app shell.
    $appStub = Join-Path $temp 'HostApp.kt'
    [IO.File]::WriteAllText($appStub,@'
package net.ankio.ledger
class LedgerApp:android.app.Application() {
    val executionLog:net.ankio.ledger.data.ExecutionLog get() = error("App shell outside host regression")
}
'@,[Text.UTF8Encoding]::new($false))
    $captureStub = Join-Path $temp 'HostCapture.kt'
    [IO.File]::WriteAllText($captureStub,@'
package net.ankio.ledger.capture
fun captureServiceComponent(context:android.content.Context):android.content.ComponentName =
    error("Accessibility service outside host regression")
'@,[Text.UTF8Encoding]::new($false))
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $aarJars = @()
    foreach ($name in @('monitor-1.7.1.aar','espresso-idling-resource-3.6.1.aar')) {
        $aar = $GradleHomes | ForEach-Object { Get-ChildItem (Join-Path $_ 'caches/modules-2/files-2.1') -Recurse -Filter $name -ErrorAction SilentlyContinue } | Select-Object -First 1
        if (!$aar) { throw "Missing cached AndroidX test dependency: $name" }
        $unpacked = Join-Path $temp $name
        [IO.Compression.ZipFile]::ExtractToDirectory($aar.FullName,$unpacked)
        $aarJars += Join-Path $unpacked 'classes.jar'
    }
    $classes = Join-Path $temp 'classes'
    # Compile against the public Android API; the instrumented Robolectric jar is runtime-only.
    $compileClasspath = (@($sdkAndroid) + $aarJars + $jars) -join [IO.Path]::PathSeparator
    $testClasspath = (@($android) + $aarJars + $jars) -join [IO.Path]::PathSeparator
    $data = @('LedgerStore','LedgerReadView','LedgerAccount','AccountPostings','AccountTransfers',
        'BillCategories','BillTags','MerchantNames','TransactionIdentity','RefundLedger','ScreenshotStore',
        'RecognitionImagePolicy','LegacyScreenshots','LedgerBackup','LegacyLedgerImport','LegacyFormat','ExecutionLog')
    $sources = @(Get-ChildItem "$root/core/src/main" -Recurse -Filter '*.kt' | ForEach-Object FullName)
    $sources += @($data | ForEach-Object { "$root/app/src/main/java/net/ankio/ledger/data/$_.kt" })
    $sources += @('MerchantIcon','IconLocalization' | ForEach-Object { "$root/app/src/main/java/net/ankio/ledger/ocr/$_.kt" })
    $sources += "$root/app/src/main/java/net/ankio/ledger/capture/ChannelSettings.kt"
    $sources += @($appStub,$captureStub,"$root/app/src/test/java/net/ankio/ledger/data/CategoryCompletionHostTest.kt")
    $compileArgs = Join-Path $temp 'compile.args'
    SaveArgs $compileArgs (@('-cp',$compileClasspath,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect',
        '-jvm-target','21','-classpath',$compileClasspath,'-d',$classes) + $sources)
    & $java "@$compileArgs"
    if ($LASTEXITCODE -ne 0) { throw "Host compilation failed: $LASTEXITCODE" }
    $testArgs = Join-Path $temp 'test.args'
    SaveArgs $testArgs @('-Drobolectric.offline=true',"-Drobolectric.dependency.dir=$([IO.Path]::GetDirectoryName($android))",
        '-cp',"$classes$([IO.Path]::PathSeparator)$testClasspath",'org.junit.runner.JUnitCore','net.ankio.ledger.data.CategoryCompletionHostTest')
    & $java "@$testArgs"
    if ($LASTEXITCODE -ne 0) { throw "Native SQLite host regression failed: $LASTEXITCODE" }
} finally {
    if (Test-Path $temp) { Remove-Item $temp -Recurse -Force }
}
