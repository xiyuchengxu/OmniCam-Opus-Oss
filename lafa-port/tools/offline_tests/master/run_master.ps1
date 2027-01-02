# Run after :app:assembleDebug. The JSON jar is a host test dependency only.
param(
    [Parameter(Mandatory)][string]$AndroidJson,
    [string]$KotlinStdlib
)
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$sdk = (Get-Content (Join-Path $project 'local.properties') | Where-Object { $_ -like 'sdk.dir=*' }) -replace '^sdk.dir=', ''
$platform = Join-Path $sdk 'platforms/android-37.0/android.jar'
$classes = Join-Path $project 'app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes'
$source = Join-Path $project 'app/src/main/java/local/jiege'
if (!(Test-Path (Join-Path $classes 'local/jiege/ui/DiagnosticsKt.class'))) {
    throw 'Build :app:assembleDebug before running the compiled command tests.'
}
if (!$KotlinStdlib) {
    $cache = Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib'
    $KotlinStdlib = Get-ChildItem $cache -Recurse -Filter 'kotlin-stdlib-2*.jar' |
        Where-Object { $_.Name -match '^kotlin-stdlib-2\.[0-9.]+\.jar$' } |
        Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
}
$jar = (Resolve-Path -LiteralPath $AndroidJson).Path
if ((Get-FileHash -LiteralPath $jar).Hash -ne 'DFB7BAE2F404CFE0B72B4D23944698CB716B7665171812A0A4D0F5926C0FAC79') {
    throw 'Expected com.vaadin.external.google:android-json:0.0.20131108.vaadin1'
}
$out = Join-Path $project 'build/gt8-master-tests'
New-Item -ItemType Directory -Path $out -Force | Out-Null
$cp = "$out;$classes;$KotlinStdlib;$platform"
python -X utf8 (Join-Path $PSScriptRoot 'offline_gt8_master_state_test.py')
if ($LASTEXITCODE -ne 0) { throw 'Master state tests failed' }
javac --release 17 -encoding UTF-8 -d $out -cp $cp (Join-Path $PSScriptRoot 'MasterCommandTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Command test compile failed' }
java -cp $cp local.jiege.ui.MasterCommandTest
if ($LASTEXITCODE -ne 0) { throw 'Command tests failed' }
$files = Get-ChildItem (Join-Path $source 'master') -Filter '*.java' | ForEach-Object FullName
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d $out -cp $jar $files `
    (Join-Path $source 'hook/master/MasterM1Config.java') (Join-Path $PSScriptRoot 'MasterM1ConfigTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Config test compile failed' }
java -cp "$out;$jar" local.jiege.hook.master.MasterM1ConfigTest `
    (Join-Path $project '../module/lafa_look/payload/stock/camera_unit_config')
if ($LASTEXITCODE -ne 0) { throw 'Config tests failed' }
$javac = Join-Path $project 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
$xposed = Join-Path $project 'app/libs/api-82.jar'
$bridgeCp = "$javac;$out;$platform;$xposed"
$macroCp = "$jar;$bridgeCp"
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d $out -cp $bridgeCp (Join-Path $PSScriptRoot '../video/VideoLutPolicyTest.java') (Join-Path $PSScriptRoot '../video/ProVideoWideTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Video LUT policy test compile failed' }
java -cp $bridgeCp local.jiege.hook.video.VideoLutPolicyTest
if ($LASTEXITCODE -ne 0) { throw 'Video LUT policy tests failed' }
java -cp $bridgeCp local.jiege.hook.video.ProVideoWideTest
if ($LASTEXITCODE -ne 0) { throw 'Pro video zoom tests failed' }
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d $out -cp $bridgeCp (Join-Path $PSScriptRoot '../gr/GrLensRangeTest.java')
if ($LASTEXITCODE -ne 0) { throw 'GR zoom test compile failed' }
java -cp $bridgeCp local.jiege.hook.gr.GrLensRangeTest
if ($LASTEXITCODE -ne 0) { throw 'GR zoom test failed' }
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d $out -cp $macroCp (Join-Path $PSScriptRoot 'Gt8MacroWindowTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Macro rule test compile failed' }
java -cp $macroCp local.jiege.hook.unlock25mp.Gt8MacroWindowTest
if ($LASTEXITCODE -ne 0) { throw 'Macro rule test failed' }
foreach ($test in 'Gt8ProSnapshotTest', 'Gt8MasterExtrasTest', 'MasterPanelLayoutTest', 'MasterPreviewTablesTest', 'Gt8MasterR7Test', 'Gt8MasterCaptureTest', 'Gt8MasterR9Test', 'Gt8MasterR10Test', 'Gt8MasterR11Test', 'Gt8MasterR12Test', 'Gt8DngPreviewTest', 'Gt8MasterR14Test', 'Gt8RawMaxTest', 'Gt8Raw50Test', 'Gt8MasterLiveTest', 'Gt8JpgMaxHdrTest', 'MasterOutputTest', 'MasterRecipeTest') {
    javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d $out -cp $bridgeCp (Join-Path $PSScriptRoot "$test.java")
    if ($LASTEXITCODE -ne 0) { throw "$test compile failed" }
    $testArgs = @()
    if ($test -eq 'MasterPreviewTablesTest') {
        $testArgs += Join-Path $project '../module/lafa_look/payload/master/master64_luma.lmt'
    }
    java -cp $bridgeCp "local.jiege.hook.master.$test" @testArgs
    if ($LASTEXITCODE -ne 0) { throw "$test failed" }
}
