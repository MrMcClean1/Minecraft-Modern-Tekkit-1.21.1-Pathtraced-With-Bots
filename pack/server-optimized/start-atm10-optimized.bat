@echo off
setlocal
cd /D "%~dp0"
set NEOFORGE_VERSION=21.1.268

if not defined ATM10_JAVA set ATM10_JAVA=java
"%ATM10_JAVA%" -version 1>nul 2>nul || (
    echo [ERROR] Java 21+ is required for ATM10 1.21.1 NeoForge.
    pause
    exit /b 1
)

if not exist "libraries\net\neoforged\neoforge\%NEOFORGE_VERSION%\win_args.txt" (
    echo [INFO] Installing NeoForge %NEOFORGE_VERSION% server runtime...
    "%ATM10_JAVA%" -jar "neoforge-%NEOFORGE_VERSION%-installer.jar" --installServer
)

if not exist "eula.txt" (
    echo eula=true> eula.txt
)

echo [INFO] Starting Optimized ATM10 v8.7 Path-Traced + Bots Server...
"%ATM10_JAVA%" @user_jvm_args.txt @libraries\net\neoforged\neoforge\%NEOFORGE_VERSION%\win_args.txt --nogui %*
