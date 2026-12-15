$ErrorActionPreference = "Continue"
Set-Location $PSScriptRoot

if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    Write-Host "ERROR: Maven ('mvn') was not found on PATH." -ForegroundColor Red
    Write-Host "To build from source on this PC, install JDK 21 and Maven 3.9+."
    Write-Host "OR copy the pre-built 'dist\Syncra\' folder from your main PC (zero installs needed)."
    exit 1
}

if (-not (Get-Command jpackage -ErrorAction SilentlyContinue)) {
    Write-Host "ERROR: 'jpackage' was not found on PATH (JDK 21 is required)." -ForegroundColor Red
    Write-Host "Install JDK 21 (e.g., Eclipse Temurin 21) and ensure its bin folder is on PATH,"
    Write-Host "OR copy the pre-built 'dist\Syncra\' folder from your main PC (zero installs needed)."
    exit 1
}

Write-Host "Cleaning previous jpackage staging and output..."
if (Test-Path "target\jpackage-input") {
    Remove-Item -Recurse -Force "target\jpackage-input"
}
if (Test-Path "dist\Syncra") {
    Remove-Item -Recurse -Force "dist\Syncra"
}

Write-Host "Building Syncra JAR..."
mvn package -DskipTests
if ($LASTEXITCODE -ne 0) {
    Write-Host "ERROR: 'mvn package -DskipTests' failed (exit code $LASTEXITCODE)." -ForegroundColor Red
    exit 1
}

Write-Host "Collecting runtime dependencies..."
mvn dependency:copy-dependencies "-DoutputDirectory=target/jpackage-input" "-DincludeScope=runtime"
if ($LASTEXITCODE -ne 0) {
    Write-Host "ERROR: 'mvn dependency:copy-dependencies' failed (exit code $LASTEXITCODE)." -ForegroundColor Red
    exit 1
}

Copy-Item "target\syncra-1.0.0-SNAPSHOT.jar" "target\jpackage-input\"

Write-Host "Packaging standalone Windows app-image via jpackage..."
jpackage `
    --type app-image `
    --name Syncra `
    --app-version 1.0.0 `
    --input target/jpackage-input `
    --main-jar syncra-1.0.0-SNAPSHOT.jar `
    --main-class com.syncra.Launcher `
    --dest dist
if ($LASTEXITCODE -ne 0) {
    Write-Host "ERROR: 'jpackage' failed (exit code $LASTEXITCODE)." -ForegroundColor Red
    exit 1
}

Write-Host ""
Write-Host "SUCCESS: Portable launcher built at: dist\Syncra\Syncra.exe" -ForegroundColor Green
