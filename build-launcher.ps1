$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

Write-Host "Cleaning previous jpackage staging and output..."
if (Test-Path "target\jpackage-input") {
    Remove-Item -Recurse -Force "target\jpackage-input"
}
if (Test-Path "dist\Syncra") {
    Remove-Item -Recurse -Force "dist\Syncra"
}

Write-Host "Building Syncra JAR..."
mvn package -DskipTests
if ($LASTEXITCODE -ne 0) { throw "mvn package failed with exit code $LASTEXITCODE" }

Write-Host "Collecting runtime dependencies..."
mvn dependency:copy-dependencies "-DoutputDirectory=target/jpackage-input" "-DincludeScope=runtime"
if ($LASTEXITCODE -ne 0) { throw "mvn dependency:copy-dependencies failed with exit code $LASTEXITCODE" }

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
if ($LASTEXITCODE -ne 0) { throw "jpackage failed with exit code $LASTEXITCODE" }

Write-Host ""
Write-Host "SUCCESS: Portable launcher built at: dist\Syncra\Syncra.exe"
