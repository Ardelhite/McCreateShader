@echo off
rem Run the Vulkan layer without Minecraft, on Windows.
rem
rem   gradlew headlessDist          :: build build\headless
rem   build\headless\headless-run.cmd
rem
rem Set JAVA_HOME if java is not on PATH. A portable JDK works: unzip it and
rem point JAVA_HOME at the extracted folder. Nothing needs installing.
rem
rem Exit status is 0 only when a device was found, the compute self-test matched
rem the CPU reference, and validation reported nothing. Status 2 means no Vulkan
rem device, which is the expected answer on a machine with no Vulkan driver.

setlocal

set "here=%~dp0"
set "output=%~1"
if "%output%"=="" set "output=%here%results"

if defined JAVA_HOME (
    set "java=%JAVA_HOME%\bin\java.exe"
) else (
    set "java=java"
)

echo java:   %java%
"%java%" -version 2>&1
echo output: %output%
echo.

"%java%" ^
  -Dorg.slf4j.simpleLogger.showThreadName=false ^
  -Dorg.slf4j.simpleLogger.logFile=System.out ^
  -cp "%here%lib\*" ^
  com.novacraftshader.headless.HeadlessMain ^
  "%output%"

exit /b %ERRORLEVEL%
