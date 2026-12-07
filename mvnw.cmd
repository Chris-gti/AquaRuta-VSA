@ECHO OFF
SETLOCAL

IF NOT EXIST "%JAVA_HOME%\bin\java.exe" (
    FOR /F "delims=" %%I IN ('where java 2^>nul') DO (
        IF NOT EXIST "%JAVA_HOME%\bin\java.exe" (
            FOR %%P IN ("%%~dpI..") DO SET "JAVA_HOME=%%~fP"
        )
    )
)

IF NOT EXIST "%JAVA_HOME%\bin\java.exe" (
    FOR /D %%D IN ("C:\Program Files\Java\jdk-*") DO (
        IF EXIST "%%~D\bin\java.exe" SET "JAVA_HOME=%%~D"
    )
)

IF NOT EXIST "%JAVA_HOME%\bin\java.exe" (
    IF EXIST "C:\Program Files\Java\latest\bin\java.exe" (
        SET "JAVA_HOME=C:\Program Files\Java\latest"
    )
)

SET "DIR=%~dp0"
CALL "%DIR%.mvn\apache-maven-3.9.9\bin\mvn.cmd" %*
EXIT /B %ERRORLEVEL%
