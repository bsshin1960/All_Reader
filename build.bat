@echo off
cd /d "%~dp0"
set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
if exist app\build\outputs\apk\debug\app-debug.apk del /q app\build\outputs\apk\debug\app-debug.apk
echo BUILD_START %date% %time% > build_log.txt
call gradlew.bat assembleDebug --console=plain >> build_log.txt 2>&1
if exist app\build\outputs\apk\debug\app-debug.apk (
  if not exist release mkdir release
  copy /y app\build\outputs\apk\debug\app-debug.apk release\AllReader-v0.91.apk >nul
  echo BUILD_OK >> build_log.txt
) else (
  echo BUILD_FAIL >> build_log.txt
)
echo BUILD_END %time% >> build_log.txt
