@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Deploy-DevSwaggerHttps.ps1"
set "rc=%errorlevel%"
pause
exit /b %rc%
