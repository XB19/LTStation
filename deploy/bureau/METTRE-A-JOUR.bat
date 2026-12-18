@echo off
rem Mise a jour d'un POSTE DE BUREAU LTStation : double-cliquer, puis repondre Oui a Windows.
net session >nul 2>&1
if errorlevel 1 (
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0maj-bureau.ps1"
echo.
pause
