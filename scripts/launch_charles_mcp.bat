@echo off
setlocal
REM Charles Native MCP Windows CMD wrapper (delegates to launch_charles_mcp.ps1)
set "SCRIPT_DIR=%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT_DIR%launch_charles_mcp.ps1" %*
exit /b %ERRORLEVEL%
