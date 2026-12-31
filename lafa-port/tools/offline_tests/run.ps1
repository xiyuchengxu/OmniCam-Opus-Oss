# Plain JVM regression tests. Run a Gradle build once to populate the offline cache.
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$sdk = $env:ANDROID_HOME
$properties = Join-Path $project 'local.properties'
if (Test-Path -LiteralPath $properties) {
    $entry = Get-Content -LiteralPath $properties | Where-Object { $_ -like 'sdk.dir=*' } | Select-Object -First 1
    if ($entry) { $sdk = $entry.Substring(8).Replace('\:', ':').Replace('\\', '\') }
}
if (!$sdk) { throw 'Set ANDROID_HOME or sdk.dir in local.properties' }
$android = Get-ChildItem (Join-Path $sdk 'platforms') -Directory |
    Where-Object { $_.Name -match '^android-37(\.0)?$' } |
    ForEach-Object { Join-Path $_.FullName 'android.jar' } | Where-Object { Test-Path $_ } | Select-Object -First 1
if (!$android) { throw 'Install Android SDK Platform 37' }

# Use the real app classes so new hook and OCR dependencies are resolved by Gradle.
& (Join-Path $project 'gradlew.bat') -p $project --offline --console=plain :app:compileDebugJavaWithJavac
if ($LASTEXITCODE -ne 0) { throw 'Debug Java compilation failed' }
$classes = Join-Path $project 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
$xposed = Join-Path $project 'app/libs/api-82.jar'
$out = Join-Path $project 'build/gt8-filter-tests'
New-Item -ItemType Directory -Path $out -Force | Out-Null

# Keep the reflection shim ahead of Xposed's compile-only stubs at runtime.
$cp = "$classes;$xposed;$android"
$sources = @('shim/de/robv/android/xposed/XposedHelpers.java', 'FiltersOfflineTest.java',
    'JpegModelPatcherOfflineTest.java', 'gallery/Raw50DetailsTest.java') |
    ForEach-Object { Join-Path $PSScriptRoot $_ }
& javac --release 17 -encoding UTF-8 -d $out -cp $cp $sources
if ($LASTEXITCODE -ne 0) { throw 'Offline test compilation failed' }
foreach ($test in 'FiltersOfflineTest', 'JpegModelPatcherOfflineTest', 'local.jiege.hook.gallery.Raw50DetailsTest') {
    & java '-Dfile.encoding=UTF-8' -cp "$out;$cp" $test
    if ($LASTEXITCODE -ne 0) { throw "$test failed" }
}
