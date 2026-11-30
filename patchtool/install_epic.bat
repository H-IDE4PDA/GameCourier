@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set "CSC=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if not exist "%CSC%" set "CSC=%WINDIR%\Microsoft.NET\Framework\v4.0.30319\csc.exe"
if not exist "%CSC%" goto no_csc
set "OUT=%TEMP%\GameCourier"
if not exist "%OUT%" mkdir "%OUT%"
"%CSC%" /nologo /optimize+ /target:exe /out:"%OUT%\gamecourier_egl.exe" "GameCourier\apply.cs" > "%OUT%\compile.log" 2>&1
if errorlevel 1 goto compile_failed
"%OUT%\gamecourier_egl.exe" --egl "%~dp0." --lang @LANG@
exit /b %errorlevel%

:no_csc
echo The C# compiler of .NET Framework 4 was not found: %CSC%
pause
exit /b 1

:compile_failed
type "%OUT%\compile.log"
echo.
echo Could not build the installer. Send this text to the developer.
pause
exit /b 1
