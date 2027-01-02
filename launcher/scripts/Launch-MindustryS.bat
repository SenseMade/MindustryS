@echo off
setlocal EnableExtensions
chcp 65001 >nul 2>&1
title MindustryS Launcher

set "SCRIPT_DIR=%~dp0"
set "JAR=%SCRIPT_DIR%MindustryS-Launcher.jar"

if not exist "%JAR%" (
    echo ============================================================================
    echo  MindustryS Launcher - File Not Found
    echo ============================================================================
    echo  Could not find "MindustryS-Launcher.jar" next to this script:
    echo    "%JAR%"
    echo.
    echo  Please keep Launch-MindustryS.bat and MindustryS-Launcher.jar in the same folder.
    echo  请将 Launch-MindustryS.bat 与 MindustryS-Launcher.jar 放在同一文件夹中。
    echo  Поместите Launch-MindustryS.bat и MindustryS-Launcher.jar в одну папку.
    echo ============================================================================
    pause
    exit /b 1
)

set "JAVA17="
set "JAVA8="

:: 1. Check JAVA_HOME first
if defined JAVA_HOME (
    call :check_java "%JAVA_HOME%\bin\java.exe"
)
if defined JAVA17 goto :launch

:: 2. Scan standard Windows JDK/JRE vendor directories (prefers Java 17+ with Swing/java.desktop)
for %%R in ("%ProgramFiles%" "C:\Program Files" "%ProgramFiles(x86)%" "C:\Program Files (x86)" "%LOCALAPPDATA%\Programs") do (
    if not "%%~R"=="" if exist "%%~R" (
        for %%V in ("Eclipse Adoptium" "Java" "Microsoft" "Zulu" "BellSoft" "Amazon Corretto" "Oracle" "OpenJDK" "Semeru" "SapMachine" "AdoptOpenJDK") do (
            if exist "%%~R\%%~V" (
                for /d %%D in ("%%~R\%%~V\*") do (
                    if not defined JAVA17 (
                        call :check_java "%%~D\bin\java.exe"
                    )
                )
            )
        )
    )
)
if defined JAVA17 goto :launch

:: 3. Check java on PATH
for /f "delims=" %%P in ('where java 2^>nul') do (
    if not defined JAVA17 (
        call :check_java "%%~P"
    )
)

:launch
set "CHOSEN=%JAVA17%"
if not defined CHOSEN set "CHOSEN=%JAVA8%"

if not defined CHOSEN (
    echo ============================================================================
    echo  Java 17 ^(Desktop JRE/JDK^) Not Found / 未检测到桌面版 Java / Не найдена Java
    echo ============================================================================
    echo.
    echo  [EN] MindustryS Launcher needs Java 17+ ^(or Java 8+ with Swing^) installed.
    echo       Note: Steam Mindustry's bundled JRE does NOT include the launcher UI.
    echo       Download Temurin Java 17 LTS ^(Windows x64 .msi^):
    echo         https://adoptium.net/temurin/releases/?version=17
    echo.
    echo  [ZH] 启动器需要安装桌面版 Java 17+（Steam 原版自带的精简 JRE 不含界面组件）。
    echo       请下载并安装 Temurin Java 17 LTS（选择 Windows x64 .msi 安装包）：
    echo         https://adoptium.net/temurin/releases/?version=17
    echo.
    echo  [RU] Для запуска лаунчера требуется Java 17+ ^(с поддержкой Swing^).
    echo       Встроенная JRE из Steam не содержит GUI-модули лаунчера.
    echo       Скачайте Temurin Java 17 LTS ^(Windows x64 .msi^):
    echo         https://adoptium.net/temurin/releases/?version=17
    echo.
    echo ============================================================================
    set /p "OPEN_DL=Open Java 17 download page now? [Y/N] / 立即打开下载页面？[Y/N]: "
    if /i "%OPEN_DL%"=="Y" (
        start "" "https://adoptium.net/temurin/releases/?version=17"
    )
    exit /b 1
)

:: Prefer javaw.exe sibling so no console window stays open once launcher starts
set "GUI_JAVA=%CHOSEN%"
for %%F in ("%CHOSEN%") do (
    if exist "%%~dpFjavaw.exe" set "GUI_JAVA=%%~dpFjavaw.exe"
)

if /i "%~1"=="--check-only" (
    echo FOUND_JAVA=%CHOSEN%
    echo GUI_JAVA=%GUI_JAVA%
    exit /b 0
)

start "" "%GUI_JAVA%" -Dsun.java2d.uiScale.enabled=true -jar "%JAR%" %*
exit /b 0

:check_java
set "CAND=%~1"
if not exist "%CAND%" exit /b 0

:: Extract Java major version via java -version (no pipe to avoid cmd.exe quote stripping)
set "RAW_VER="
set "VER_MAJOR=0"
for /f "tokens=1,2,3" %%A in ('""%CAND%" -version 2>&1"') do (
    if /i "%%~B"=="version" set "RAW_VER=%%~C"
)
if not defined RAW_VER exit /b 0
for /f "tokens=1,2 delims=._-" %%X in ("%RAW_VER%") do (
    if "%%X"=="1" (
        set "VER_MAJOR=%%Y"
    ) else (
        set "VER_MAJOR=%%X"
    )
)
set "RAW_VER="

:: Verify numeric and >= 8
set /a "VER_NUM=%VER_MAJOR%" 2>nul
if %VER_NUM% LSS 8 exit /b 0

:: For Java 9+, require java.desktop module (excludes stripped headless JREs like Steam's jlink JRE)
if %VER_NUM% GEQ 9 (
    set "HAS_DESKTOP="
    for /f "delims=@ " %%M in ('""%CAND%" --list-modules 2>nul"') do (
        if /i "%%M"=="java.desktop" set "HAS_DESKTOP=1"
    )
    if not defined HAS_DESKTOP exit /b 0
)

if %VER_NUM% GEQ 17 (
    if not defined JAVA17 set "JAVA17=%CAND%"
) else (
    if not defined JAVA8 set "JAVA8=%CAND%"
)
exit /b 0
