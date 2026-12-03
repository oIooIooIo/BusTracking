@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Deploy-DevSwagger.ps1"
set "rc=%errorlevel%"
pause
exit /b %rc%
