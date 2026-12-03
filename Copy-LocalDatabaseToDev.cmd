@echo off
setlocal
set "repo=%~dp0"
if not exist "%repo%scripts\environment\Copy-LocalDatabaseToDev.ps1" set "repo=%USERPROFILE%\Documents\BusTracking\BusTracking\"
set "exportdir=%repo%offline-package"
if not exist "%exportdir%" mkdir "%exportdir%"
echo Exporting LOCAL database...
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%repo%scripts\environment\Copy-LocalDatabaseToDev.ps1" > "%exportdir%\local-export.log" 2>&1
set "result=%errorlevel%"
if not "%result%"=="0" (
    powershell.exe -NoProfile -Command "$p=Get-NetTCPConnection -State Listen -LocalPort 5432 -ErrorAction SilentlyContinue; if ($p) { $p | Select-Object LocalAddress,LocalPort,OwningProcess,@{n='Process';e={(Get-Process -Id $_.OwningProcess -ErrorAction SilentlyContinue).ProcessName}} | Format-Table } else { Write-Output 'No Windows TCP listener found on port 5432.' }; Get-Service -Name '*postgres*','com.docker.service','WSLService' -ErrorAction SilentlyContinue | Format-Table Name,Status; Get-Command pg_dump.exe -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source" >> "%exportdir%\local-export.log" 2>&1
)
type "%exportdir%\local-export.log"
pause
exit /b %result%
