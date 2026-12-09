@echo off
setlocal
set "JAVA_EXE=java.exe"
if defined JAVA_HOME set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
pushd "%~dp0..\gas-admin\target" || exit /b 1
"%JAVA_EXE%" -Xms256m -Xmx1024m -XX:MetaspaceSize=128m -XX:MaxMetaspaceSize=512m -jar gas-admin.jar --spring.profiles.active=dev --server.address=127.0.0.1 --gas.h5.identity-v1.enabled=true --spring.quartz.job-store-type=memory --spring.quartz.auto-startup=false
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%
