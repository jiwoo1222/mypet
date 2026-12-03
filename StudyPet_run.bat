@echo off
where javaw >nul 2>nul
if errorlevel 1 (
  echo Java not found. Please install Java 11 or newer: https://adoptium.net
  pause
  exit /b
)
start "" javaw -jar "%~dp0StudyPet.jar"
