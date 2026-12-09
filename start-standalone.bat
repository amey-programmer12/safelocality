@echo off
cd /d "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-launcher.ps1" -Mode standalone
if errorlevel 1 pause
