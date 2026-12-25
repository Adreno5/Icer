@echo off
setlocal
cd /d "%~dp0"
start "" pythonw.exe "%~dp0Icer3D\window.py" %*
