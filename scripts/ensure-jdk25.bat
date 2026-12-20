@echo off
rem Find a JDK 25+ and set JAVA_HOME / PATH for the caller.
rem Do not setlocal here: the caller needs the updated JAVA_HOME.

set "JAER_JDK25_READY="

call :try_home "%JAVA_HOME%"
if not errorlevel 1 goto :eof

for /f "delims=" %%J in ('where java 2^>nul') do call :try_path_java "%%J"
if defined JAER_JDK25_READY goto :eof

call :try_glob "%USERPROFILE%\jdk-25*"
if not errorlevel 1 goto :eof
call :try_glob "%USERPROFILE%\jdk-*"
if not errorlevel 1 goto :eof
call :try_glob "%ProgramFiles%\Eclipse Adoptium\jdk-25*"
if not errorlevel 1 goto :eof
call :try_glob "%ProgramFiles%\Java\jdk-25*"
if not errorlevel 1 goto :eof
call :try_glob "%ProgramFiles%\Microsoft\jdk-25*"
if not errorlevel 1 goto :eof
call :try_glob "%ProgramFiles%\Amazon Corretto\jdk-25*"
if not errorlevel 1 goto :eof
if defined ProgramFiles(x86) call :try_glob "%ProgramFiles(x86)%\Eclipse Adoptium\jdk-25*"
if not errorlevel 1 goto :eof
if defined LOCALAPPDATA call :try_glob "%LOCALAPPDATA%\Programs\Eclipse Adoptium\jdk-25*"
if not errorlevel 1 goto :eof

echo No JDK 25+ found for jAER.
echo jAER compiles to Java 25 bytecode and needs JDK 25+ to compile and to run from git ^(ant compile / ant run^).
echo.
echo Install Eclipse Temurin 25 ^(LTS^) from https://adoptium.net/
echo   Windows:  https://adoptium.net/temurin/releases/?os=windows^&package=jdk^&version=25
echo             or  winget install EclipseAdoptium.Temurin.25.JDK
echo.
echo Then put that JDK on PATH and set JAVA_HOME to it. Confirm with:  java -version
exit /b 1

:try_path_java
if defined JAER_JDK25_READY exit /b 0
call :try_java "%~1"
if errorlevel 1 exit /b 0
set "JAER_JDK25_READY=1"
exit /b 0

:try_glob
for /d %%D in ("%~1") do call :try_glob_one "%%~fD"
if defined JAER_JDK25_READY exit /b 0
exit /b 1

:try_glob_one
if defined JAER_JDK25_READY exit /b 0
call :try_home "%~1"
if errorlevel 1 exit /b 0
set "JAER_JDK25_READY=1"
exit /b 0

:try_home
if "%~1"=="" exit /b 1
if not exist "%~1\bin\java.exe" exit /b 1
call :try_java "%~1\bin\java.exe"
exit /b %ERRORLEVEL%

:try_java
if "%~1"=="" exit /b 1
if not exist "%~1" exit /b 1
set "JAER_JAVA_BIN=%~1"
set "JAER_JAVA_VER="
set "JAER_JAVA_MAJOR="
rem Do not run java -version inside for /f: Program Files (x86) breaks the parser.
if not exist "%TEMP%\jaer" mkdir "%TEMP%\jaer"
set "JAER_VER_FILE=%TEMP%\jaer\java-version-%RANDOM%.txt"
"%JAER_JAVA_BIN%" -version >"%JAER_VER_FILE%" 2>&1
if not exist "%JAER_VER_FILE%" exit /b 1
for /f "usebackq tokens=3" %%V in (`findstr /i /c:"version" "%JAER_VER_FILE%"`) do set "JAER_JAVA_VER=%%~V"
del "%JAER_VER_FILE%" >nul 2>&1
if not defined JAER_JAVA_VER exit /b 1
set "JAER_JAVA_VER=%JAER_JAVA_VER:"=%"
for /f "tokens=1 delims=." %%M in ("%JAER_JAVA_VER%") do set "JAER_JAVA_MAJOR=%%M"
if "%JAER_JAVA_MAJOR%"=="1" (
    for /f "tokens=2 delims=." %%M in ("%JAER_JAVA_VER%") do set "JAER_JAVA_MAJOR=%%M"
)
if not defined JAER_JAVA_MAJOR exit /b 1
echo %JAER_JAVA_MAJOR%| findstr /r "^[1-9][0-9]*$" >nul
if errorlevel 1 exit /b 1
if %JAER_JAVA_MAJOR% LSS 25 exit /b 1

for %%I in ("%JAER_JAVA_BIN%") do set "JAER_JAVA_HOME=%%~dpI.."
for %%I in ("%JAER_JAVA_HOME%") do set "JAVA_HOME=%%~fI"
set "PATH=%JAVA_HOME%\bin;%PATH%"
echo Using JDK %JAVA_HOME%
exit /b 0
