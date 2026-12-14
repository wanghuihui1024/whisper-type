@echo off
chcp 65001 >nul
title Install Confirm Auto Clicker (monitor only)
echo  Monitoring phone screen... auto-click install confirm buttons.
echo  Close this window to stop.
echo.
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0adb-auto-install.ps1" -MonitorOnly
pause
