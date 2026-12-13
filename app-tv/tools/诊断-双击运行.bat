@echo off
chcp 65001 >nul 2>nul
setlocal
cd /d "%~dp0"

set PY=
where python >nul 2>nul && set PY=python
if "%PY%"=="" ( where py >nul 2>nul && set PY=py )
if "%PY%"=="" ( where python3 >nul 2>nul && set PY=python3 )

if "%PY%"=="" (
  echo.
  echo   没找到 Python。
  echo   到 https://www.python.org/downloads/ 装一个，安装时勾选 "Add Python to PATH"，
  echo   然后再双击本文件。
  echo.
  pause
  exit /b 1
)

%PY% "%~dp0ysp_probe.py" %*
echo.
pause
