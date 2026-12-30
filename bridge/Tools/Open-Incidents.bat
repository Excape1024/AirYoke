@echo off
setlocal
if not defined LOCALAPPDATA exit /b 1
set "folder=%LOCALAPPDATA%\AirYoke\Incidents"
if not exist "%folder%\" mkdir "%folder%"
if not exist "%folder%\" exit /b 1
start "" "%SystemRoot%\explorer.exe" "%folder%"
