@echo off
setlocal DisableDelayedExpansion
rem Keep each Java classpath entry relative to the mod folder, including on UNC installations.
set "MOD_DIR=%~dp0"
for %%I in ("%~dp0..\..") do set "GAME_ROOT=%%~fI"
set "GAME_JAVA=%GAME_ROOT%\jre\bin\javaw.exe"
if not exist "%GAME_JAVA%" (
    echo Could not find the game's Java in "%GAME_ROOT%\jre\bin".
    echo Place the coop folder under the game's mods folder and check the game installation.
    pause
    exit /b 1
)
set "LAUNCHER_CP=jars\coop-launcher.jar;jars\flatlaf.jar;jars\coop.jar;..\..\starsector-core\json.jar;..\..\starsector-core\log4j-1.2.9.jar"
start "" /D "%MOD_DIR%." "%GAME_JAVA%" -cp "%LAUNCHER_CP%" coop.launcher.CoopLauncherApp
exit /b %errorlevel%
