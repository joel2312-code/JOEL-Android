@echo off
rem Makes the key that signs JOEL for Android, so every new APK installs over the old one.
rem Run it ONCE. Keep the .jks file and the password somewhere safe (not in this folder, never on GitHub):
rem if you lose them, people have to uninstall the app before they can install a new version.
setlocal
set "KEY=%USERPROFILE%\joel-release.jks"
if exist "%KEY%" (
    echo You already have a key at %KEY%
    echo Delete it first only if you really want a new one.
    goto :secrets
)
set "KEYTOOL=keytool"
where keytool >nul 2>nul || set "KEYTOOL=%ProgramFiles%\Android\Android Studio\jbr\bin\keytool.exe"
if not "%KEYTOOL%"=="keytool" if not exist "%KEYTOOL%" (
    echo Couldn't find keytool. Install Android Studio first ^(it includes it^), then run this again.
    goto :end
)
echo Choose a password for the key ^(at least 6 characters^) and answer the questions; a name is enough.
"%KEYTOOL%" -genkeypair -v -keystore "%KEY%" -alias joel -keyalg RSA -keysize 4096 -validity 10000
if errorlevel 1 goto :end

:secrets
powershell -NoProfile -Command "[Convert]::ToBase64String([IO.File]::ReadAllBytes($env:KEY)) | Set-Content -NoNewline \"$env:USERPROFILE\joel-release.base64.txt\""
echo.
echo Now add 4 secrets on GitHub: your JOEL-Android repo, Settings, Secrets and variables, Actions, New repository secret
echo   ANDROID_KEYSTORE_BASE64   everything in %USERPROFILE%\joel-release.base64.txt (opening it now)
echo   ANDROID_KEYSTORE_PASSWORD the password you chose
echo   ANDROID_KEY_ALIAS         joel
echo   ANDROID_KEY_PASSWORD      the same password
echo Then delete joel-release.base64.txt. Keep joel-release.jks safe.
notepad "%USERPROFILE%\joel-release.base64.txt"

:end
endlocal
if /i not "%~1"=="nopause" pause
