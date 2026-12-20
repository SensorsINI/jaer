@echo off
setlocal EnableExtensions
cd /d "%~dp0.."

call "%~dp0ensure-jdk25.bat"
if errorlevel 1 exit /b 1

where ant >nul 2>&1
if errorlevel 1 (
    echo ant not found in PATH.
    echo Install Apache Ant, add it to PATH, or set NETBEANS_HOME.
    exit /b 1
)

ant %*
exit /b %ERRORLEVEL%
