@echo off
cd /d "%~dp0"
if not exist PentaAudioSender.exe (
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Build-Sender.ps1"
    if errorlevel 1 (pause & exit /b 1)
)
set "FIRETV_IP=%~1"
if not defined FIRETV_IP set /p FIRETV_IP=Fire TV IPv4:
if not defined FIRETV_IP (pause & exit /b 1)
PentaAudioSender.exe "%FIRETV_IP%" 5055 --tone
pause
