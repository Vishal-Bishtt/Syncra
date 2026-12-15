@echo off
setlocal
if not exist "%~dp0dist\Syncra\Syncra.exe" (
    echo Syncra.exe not found. Building standalone launcher...
    powershell -ExecutionPolicy Bypass -File "%~dp0build-launcher.ps1"
    if errorlevel 1 (
        echo.
        echo Build failed. See the error above.
        pause
        exit /b 1
    )
)
start "" "%~dp0dist\Syncra\Syncra.exe" --port 45456 --name Peer2
