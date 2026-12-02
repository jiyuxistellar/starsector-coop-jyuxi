@echo off
chcp 65001 >nul
setlocal
set "DEST=%LOCALAPPDATA%\Starsector-Coop-Browser"
if exist "%DEST%" (
  echo 安装目录已存在，请先重命名备份。
  pause
  exit /b 1
)
mkdir "%DEST%"
xcopy "%~dp0*" "%DEST%\" /E /I /H /Y
if errorlevel 1 exit /b 1
echo 已安装。运行 %DEST%\start.cmd。需要 Java 17 或更高版本。
pause
