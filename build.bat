@echo off
setlocal EnableExtensions
cd /d "%~dp0"

set "TASK=assembleRelease"
set "APK_REL=app\build\outputs\apk\release\app-release.apk"
set "LABEL=release"

if /I "%~1"=="fast" (
  set "TASK=assembleReleaseFast"
  set "APK_REL=app\build\outputs\apk\releaseFast\app-releaseFast.apk"
  set "LABEL=releaseFast (no R8)"
)

echo === SEC Android build (%LABEL%) ===
if /I "%~1"=="" (
  echo Astuce: build.bat fast  = sans R8, beaucoup plus rapide pour tester.
)
echo.

if not exist "gradlew.bat" (
  echo [ERREUR] gradlew.bat introuvable.
  exit /b 1
)

call gradlew.bat %TASK% --warning-mode=none
if errorlevel 1 (
  echo.
  echo [ERREUR] Build Gradle echoue.
  exit /b 1
)

if not exist "%APK_REL%" (
  echo [ERREUR] APK introuvable: %APK_REL%
  exit /b 1
)

if not exist "dist" mkdir "dist"

copy /Y "%APK_REL%" "SEC-release.apk" >nul
copy /Y "%APK_REL%" "dist\SEC-release.apk" >nul

echo.
echo [OK] APK pret:
echo   %CD%\SEC-release.apk
echo   %CD%\dist\SEC-release.apk
echo.
echo Lance install.bat pour installer via USB.
exit /b 0
