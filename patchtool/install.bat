@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
set "CSC=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if not exist "%CSC%" set "CSC=%WINDIR%\Microsoft.NET\Framework\v4.0.30319\csc.exe"
if not exist "%CSC%" (
  echo The C# compiler of .NET Framework 4 was not found: %CSC%
  pause
  exit /b 1
)
"%CSC%" /nologo /optimize+ /target:exe /out:gamecourier_patch.exe apply.cs > compile.log 2>&1
if errorlevel 1 (
  type compile.log
  echo.
  echo Could not build the installer. Send compile.log to the developer.
  pause
  exit /b 1
)
gamecourier_patch.exe "%~dp0." --lang @LANG@
exit /b %errorlevel%
