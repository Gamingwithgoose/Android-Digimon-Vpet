@echo off
cd /d "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Scripts\Build.ps1" %*
set "rc=%errorlevel%"
if not "%rc%"=="0" echo Build failed. Check the error above.
pause
exit /b %rc%
