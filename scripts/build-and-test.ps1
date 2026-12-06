<#
Builds everything under src/ and test/ into out/classes, runs the M6 tests, and can start the GUI.

  .\scripts\build-and-test.ps1                 build and run the tests
  .\scripts\build-and-test.ps1 -App            build, then start the simulator window
  .\scripts\build-and-test.ps1 -Screenshots    build, then save the report screenshots to docs/report/img
  .\scripts\build-and-test.ps1 -Jdk <folder>   use the JDK in <folder> instead of JAVA_HOME / PATH

The GUI uses M5's classes (tomasulo.memory). If they are not in src/ yet because M5's branch is not merged, the
script copies them from origin/feature/m5-memory-hierarchy into out/m5-src for the build and does not touch src/.
#>
param(
    [string]$Jdk = "",
    [switch]$App,
    [switch]$Screenshots
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Find-Tool([string]$name) {
    if ($Jdk) { $p = Join-Path $Jdk "bin\$name.exe"; if (Test-Path $p) { return $p } }
    if ($env:JAVA_HOME) { $p = Join-Path $env:JAVA_HOME "bin\$name.exe"; if (Test-Path $p) { return $p } }
    $cmd = Get-Command $name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "Cannot find $name. Install a JDK (8 or newer) and set JAVA_HOME, or pass -Jdk <folder>."
}

$javac = Find-Tool "javac"
$java = Find-Tool "java"

$sourceRoots = @("src", "test")
if (-not (Test-Path "src\tomasulo\memory\SimConfig.java")) {
    $m5 = "out\m5-src"
    if (Test-Path $m5) { Remove-Item $m5 -Recurse -Force }
    New-Item -ItemType Directory -Path $m5 | Out-Null
    git archive --format=tar --output="out\m5.tar" origin/feature/m5-memory-hierarchy src/tomasulo/memory
    if ($LASTEXITCODE -ne 0) { throw "src/tomasulo/memory is missing and origin/feature/m5-memory-hierarchy could not be read. Run 'git fetch' first." }
    tar -xf "out\m5.tar" -C $m5
    $sourceRoots += "$m5\src"
    Write-Host "Using M5's classes from origin/feature/m5-memory-hierarchy (not merged into this branch yet)."
}

$classes = "out\classes"
if (Test-Path $classes) { Remove-Item $classes -Recurse -Force }
New-Item -ItemType Directory -Path $classes | Out-Null

$files = foreach ($r in $sourceRoots) { Get-ChildItem $r -Recurse -Filter *.java | ForEach-Object { $_.FullName } }
$versionText = (& $javac -version 2>&1) | Out-String
$flags = @("-encoding", "UTF-8", "-d", $classes, "-Xlint:-options")
if ($versionText -notmatch "javac 1\.8") { $flags += @("--release", "8") }
& $javac @flags $files
if ($LASTEXITCODE -ne 0) { throw "Compilation failed." }
Write-Host "Compiled $($files.Count) files."

if ($App) {
    & $java -cp $classes tomasulo.gui.TomasuloApp
    exit $LASTEXITCODE
}
if ($Screenshots) {
    & $java -cp $classes tomasulo.gui.ScreenshotTool "docs\report\img"
    exit $LASTEXITCODE
}

$tests = @(
    "tomasulo.demo.DemoEngineTest",
    "tomasulo.gui.ConfigModelTest",
    "tomasulo.gui.SimulationControllerTest",
    "tomasulo.gui.SnapshotViewsTest",
    "tomasulo.gui.M6ProgramsTest",
    "tomasulo.gui.MainWindowTest"
)
$failed = 0
foreach ($t in $tests) {
    & $java -cp $classes $t
    if ($LASTEXITCODE -ne 0) { $failed++; Write-Host "FAILED: $t" -ForegroundColor Red }
}
if ($failed -gt 0) { throw "$failed test class(es) failed." }
Write-Host "All tests passed." -ForegroundColor Green
