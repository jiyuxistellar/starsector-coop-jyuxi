@echo off
chcp 65001 >nul
setlocal DisableDelayedExpansion
rem The native bridge opens the default browser after its loopback socket is ready.
if not exist "%~dp0start-windows.ps1" (
  echo Missing launcher files. Extract the complete coop folder before starting.
  pause
  exit /b 1
)
start "" "%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File "%~dp0start-windows.ps1"
exit /b %errorlevel%
