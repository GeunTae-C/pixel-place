@echo off
setlocal
"C:\Users\cgt\AppData\Roaming\uv\tools\graphifyy\Scripts\python.exe" -u -B "%~dp0start-frontend.py"
set "server_exit=%errorlevel%"
pause
exit /b %server_exit%
