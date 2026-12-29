@echo off
rem ===========================================================================
rem  gen-keystore.bat -- create the release signing keystore (JKS)
rem
rem  Usage: scripts\gen-keystore.bat [password] [alias]
rem
rem  Notes:
rem   * Android 4.4 only accepts v1 (JAR) signatures, so this keystore is what
rem     makes the APK installable on the head unit.
rem   * Do NOT commit keystore or passwords. local.properties / keystore are
rem     already in .gitignore.
rem   * This file is ASCII-only on purpose: cmd.exe reads .bat files using the
rem     system ANSI codepage (CP936 on a Chinese system), so UTF-8 Chinese
rem     comments get mis-decoded and their bytes can be executed as commands.
rem ===========================================================================
setlocal
set "PROJ=%~dp0.."

set "PASSWORD=%~1"
set "ALIAS=%~2"
if "%ALIAS%"=="" set "ALIAS=btprobe"
if "%PASSWORD%"=="" set /p PASSWORD=Enter keystore password (min 6 chars):
if "%PASSWORD%"=="" (
  echo [ERROR] password is empty
  exit /b 1
)

rem --- locate keytool: PATH, then portable JDK, then JAVA_HOME ---
set "KEYTOOL="
for /f "delims=" %%i in ('where keytool 2^>nul') do if not defined KEYTOOL set "KEYTOOL=%%i"
if not defined KEYTOOL if exist "%PROJ%\..\_tools\jdk\bin\keytool.exe" set "KEYTOOL=%PROJ%\..\_tools\jdk\bin\keytool.exe"
if not defined KEYTOOL if exist "%JAVA_HOME%\bin\keytool.exe" set "KEYTOOL=%JAVA_HOME%\bin\keytool.exe"
if not defined KEYTOOL goto :no_keytool

if not exist "%PROJ%\keystore" mkdir "%PROJ%\keystore"
if exist "%PROJ%\keystore\release.jks" goto :already_there

echo [INFO] keytool: %KEYTOOL%
"%KEYTOOL%" -genkeypair -v -keystore "%PROJ%\keystore\release.jks" -alias %ALIAS% -keyalg RSA -keysize 2048 -validity 10950 -storepass %PASSWORD% -keypass %PASSWORD% -dname "CN=car-diag, OU=car-headunit-test, O=local, L=Beijing, ST=Beijing, C=CN"
if errorlevel 1 goto :gen_failed

echo.
echo [OK] created keystore\release.jks
echo      alias = %ALIAS%
echo.
echo Put these in local.properties (which is NOT committed):
echo      BT_KEYSTORE_FILE=keystore/release.jks
echo      BT_KEYSTORE_PASSWORD=^<the password you just typed^>
echo      BT_KEY_ALIAS=%ALIAS%
echo      BT_KEY_PASSWORD=^<the password you just typed^>
echo.
endlocal
exit /b 0

:no_keytool
echo [ERROR] keytool.exe not found
echo         install a JDK or set JAVA_HOME, then retry
exit /b 1

:already_there
echo [WARN] keystore\release.jks already exists, not overwriting.
echo        delete it first if you really want to regenerate.
exit /b 0

:gen_failed
echo [ERROR] keytool failed
exit /b 1
