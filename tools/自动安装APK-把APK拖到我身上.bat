@echo off
chcp 65001 >nul
title APK Auto Installer (adb click confirm)
if "%~1"=="" (
  echo.
  echo  ============================================================
  echo   Drag an APK file onto this .bat icon, then it will:
  echo     1. adb install the APK
  echo     2. auto-click "Continue Install / Install / Done"
  echo  ============================================================
  echo.
  pause
  exit /b 1
)
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0adb-auto-install.ps1" -Apk "%~1"
echo.
echo  [Finished] Check logs folder if anything went wrong.
pause
