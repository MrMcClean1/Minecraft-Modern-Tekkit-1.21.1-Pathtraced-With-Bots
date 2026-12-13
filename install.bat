@echo off
setlocal
title ATM10 Path-Traced + AI Bots - 1-Click Installer
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0install.ps1" %*
if errorlevel 1 (
    echo.
    echo Installer exited with error %ERRORLEVEL%.
    pause
)
endlocal
