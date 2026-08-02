@echo off
setlocal EnableExtensions
cd /d "%~dp0"

echo === SEC Android install (ADB USB) ===
echo.

set "APK="
if exist "SEC-release.apk" set "APK=SEC-release.apk"
if not defined APK if exist "dist\SEC-release.apk" set "APK=dist\SEC-release.apk"
if not defined APK if exist "app\build\outputs\apk\release\app-release.apk" set "APK=app\build\outputs\apk\release\app-release.apk"

if not defined APK (
  echo [ERREUR] Aucun APK release trouve.
  echo Lance d'abord build.bat
  exit /b 1
)

set "ADB="
where adb >nul 2>&1 && set "ADB=adb"
if not defined ADB if defined ANDROID_HOME if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if not defined ADB if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platform-tools\adb.exe" set "ADB=%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"

if not defined ADB (
  echo [ERREUR] adb introuvable. Installe Android SDK Platform-Tools
  echo et ajoute-le au PATH, ou definis ANDROID_HOME.
  exit /b 1
)

echo APK: %APK%
echo ADB: %ADB%
echo.
echo En attente d'un appareil USB (debogage USB active)...
"%ADB%" wait-for-device
if errorlevel 1 (
  echo [ERREUR] Aucun appareil.
  exit /b 1
)

echo.
"%ADB%" devices
echo.
echo Installation...
"%ADB%" install -r "%APK%"
if errorlevel 1 (
  echo.
  echo [ERREUR] Installation echouee.
  echo Astuce: autorise le debogage USB sur le telephone, ou
  echo   adb uninstall com.sec.vault
  exit /b 1
)

echo.
echo Lancement...
"%ADB%" shell monkey -p com.sec.vault -c android.intent.category.LAUNCHER 1 >nul 2>&1

echo.
echo [OK] SEC installe (com.sec.vault)
exit /b 0
