@echo off
setlocal

set "SRC=src\GrimBypassBot.java"
set "OUT=build"
set "JAR=GrimBypassBot.jar"

if not exist "%SRC%" (
    echo [build] source not found: %SRC%
    exit /b 1
)

if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"

echo [build] compiling %SRC%
javac -d "%OUT%" "%SRC%"
if errorlevel 1 (
    echo [build] compilation failed
    exit /b 1
)

echo [build] packaging %JAR%
jar cfe "%JAR%" GrimBypassBot -C "%OUT%" .
if errorlevel 1 (
    echo [build] jar failed
    exit /b 1
)

echo [build] done: %JAR%
endlocal