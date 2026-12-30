@echo off
setlocal
cd /d "%~dp0"
set "J="
if exist "V\H\jre\bin\java.exe" set "J=%CD%\V\H\jre\bin\java.exe"
if not defined J if exist "V\G1\jre\bin\java.exe" set "J=%CD%\V\G1\jre\bin\java.exe"
if not defined J if exist "D\H\jre\bin\java.exe" set "J=%CD%\D\H\jre\bin\java.exe"
if not defined J if exist "D\G1\jre\bin\java.exe" set "J=%CD%\D\G1\jre\bin\java.exe"
if not defined J set "J=java"
"%J%" -Dfile.encoding=UTF-8 -cp "station.jar;coop-diag-export.jar;kit\coop\CoopBrowser\bridge.jar;kit\coop\CoopBrowser\lib\*;kit\coop\jars\*" desk.Station
if errorlevel 1 (
  echo Cannot open the diagnostic station. Check 64-bit Java 17 or the V\H\jre folder. No game started by this script.
  pause
)
endlocal
