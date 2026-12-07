@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul
title AquaRuta VSA - Panel de Control
cd /d "%~dp0"

REM Localizar Docker Desktop y agregarlo al PATH
set "DOCKER_APP="
if exist "%LOCALAPPDATA%\Programs\DockerDesktop\resources\bin\docker.exe" (
    set "PATH=%LOCALAPPDATA%\Programs\DockerDesktop\resources\bin;%PATH%"
    set "DOCKER_APP=%LOCALAPPDATA%\Programs\DockerDesktop\Docker Desktop.exe"
)
if exist "%ProgramFiles%\Docker\Docker\resources\bin\docker.exe" (
    set "PATH=%ProgramFiles%\Docker\Docker\resources\bin;%PATH%"
    set "DOCKER_APP=%ProgramFiles%\Docker\Docker\Docker Desktop.exe"
)

REM Manejo de parametros directos (CLI)
if /i "%~1"=="status" goto check_status_cli
if /i "%~1"=="start" goto start_all_cli
if /i "%~1"=="stop" goto stop_all_cli
if /i "%~1"=="start-wsl" goto start_wsl_cli
if /i "%~1"=="stop-wsl" goto stop_wsl_cli
if /i "%~1"=="start-db" goto start_db_cli
if /i "%~1"=="stop-db" goto stop_db_cli
if /i "%~1"=="start-backend" goto start_backend_cli
if /i "%~1"=="stop-backend" goto stop_backend_cli

:menu
cls
echo ======================================================================
echo                 AquaRuta VSA - Panel de Control
echo      Sistema Geoespacial y de Grafos [Villahermosa, Tabasco]
echo ======================================================================
echo.

call :sub_detect_status

echo  ESTADO ACTUAL DEL ENTORNO:
echo  --------------------------------------------------------------------
echo   [1] WSL (Subsistema Linux) : !WSL_STATUS!
echo   [2] Docker Desktop         : !DOCKER_STATUS!
echo   [3] Base de Datos PostGIS  : !DB_STATUS!
echo   [4] Backend Spring Boot    : !BACKEND_STATUS!
echo  --------------------------------------------------------------------
echo.
echo  CONTROL GLOBAL:
echo   [1] Ver Estado detallado
echo   [2] Encender TODO [WSL + Docker + BD PostGIS + Backend]
echo   [3] Apagar TODO [Backend + BD + Docker + WSL Shutdown]
echo.
echo  CONTROL POR COMPONENTES:
echo   [4] Encender Base de Datos [Inicia WSL/Docker si es necesario]
echo   [5] Apagar Base de Datos [Detiene contenedor PostGIS]
echo   [6] Encender Backend [Spring Boot en puerto 8080]
echo   [7] Apagar Backend [Spring Boot]
echo   [8] Encender solo WSL [wsl -e true]
echo   [9] Apagar solo WSL [wsl --shutdown (Libera memoria RAM)]
echo.
echo  ACCESOS DIRECTOS:
echo   [W] Abrir Interfaz Web [http://localhost:8080]
echo   [S] Abrir Swagger UI [http://localhost:8080/swagger-ui.html]
echo   [D] Abrir aplicacion Docker Desktop
echo   [0] Salir
echo ======================================================================
set /p "OPC=Selecciona una opcion: "

if "%OPC%"=="1" goto ver_estado
if "%OPC%"=="2" goto encender_todo
if "%OPC%"=="3" goto apagar_todo
if "%OPC%"=="4" goto encender_db
if "%OPC%"=="5" goto apagar_db
if "%OPC%"=="6" goto encender_backend
if "%OPC%"=="7" goto apagar_backend
if "%OPC%"=="8" goto encender_wsl
if "%OPC%"=="9" goto apagar_wsl
if /i "%OPC%"=="W" goto abrir_web
if /i "%OPC%"=="S" goto abrir_swagger
if /i "%OPC%"=="D" goto abrir_docker_app
if "%OPC%"=="0" goto salir

echo Opcion no valida.
timeout /t 2 >nul
goto menu

:ver_estado
cls
echo ======================================================================
echo                       ESTADO DETALLADO
echo ======================================================================
echo.
echo [1] Distribuciones WSL:
wsl -l -v
echo.
echo [2] Proceso de Memoria WSL (vmmem):
tasklist /fi "imagename eq vmmem*"
echo.
echo [3] Contenedores Docker:
docker compose ps 2>nul
if errorlevel 1 echo Docker Desktop no esta respondiendo.
echo.
echo [4] Puerto 5432 (PostgreSQL / PostGIS):
netstat -ano | findstr /R ":5432[ ]" | findstr "LISTENING"
if errorlevel 1 echo Puerto 5432 libre (Base de Datos no esta escuchando).
echo.
echo [5] Puerto 8080 (Backend Spring Boot):
netstat -ano | findstr /R ":8080[ ]" | findstr "LISTENING"
if errorlevel 1 echo Puerto 8080 libre (Backend no esta escuchando).
echo.
pause
goto menu

:encender_wsl
cls
echo Iniciando Windows Subsystem for Linux (WSL)...
call :sub_start_wsl
echo WSL iniciado correctamente.
timeout /t 2 >nul
goto menu

:apagar_wsl
cls
echo ======================================================================
echo                 APAGANDO WSL (wsl --shutdown)
echo ======================================================================
echo.
echo Deteniendo maquinas virtuales y liberando memoria RAM de vmmem...
call :sub_stop_wsl
echo WSL apagado exitosamente. Memoria liberada.
timeout /t 2 >nul
goto menu

:encender_todo
cls
echo ======================================================================
echo                   ENCENDIENDO TODOS LOS SERVICIOS
echo ======================================================================
echo.
echo [1/4] Asegurando que WSL este iniciado...
call :sub_start_wsl

echo.
echo [2/4] Verificando e iniciando Docker Desktop...
call :sub_ensure_docker
if errorlevel 1 (
    pause
    goto menu
)

echo.
echo [3/4] Levantando contenedor PostGIS con Docker Compose...
call :sub_start_db
if errorlevel 1 (
    echo [ADVERTENCIA] PostgreSQL no respondio en el puerto 5432 dentro del tiempo esperado.
)

echo.
echo [4/4] Iniciando Backend Spring Boot en ventana separada...
call :sub_start_backend
echo Backend lanzado exitosamente.
echo Espera unos segundos a que cargue el grafo vial a la memoria RAM.
timeout /t 3 >nul
goto menu

:apagar_todo
cls
echo ======================================================================
echo                   APAGANDO TODOS LOS SERVICIOS
echo ======================================================================
echo.
echo [1/4] Deteniendo Backend en puerto 8080...
call :sub_stop_backend

echo.
echo [2/4] Deteniendo contenedor de Base de Datos PostGIS...
call :sub_stop_db

echo.
echo [3/4] Cerrando aplicacion Docker Desktop...
call :sub_stop_docker_app

echo.
echo [4/4] Ejecutando wsl --shutdown para liberar toda la memoria RAM...
call :sub_stop_wsl
echo WSL apagado por completo. Memoria vmmem liberada.

echo.
echo Todos los servicios, contenedores, Docker y WSL han sido apagados.
timeout /t 3 >nul
goto menu

:encender_db
cls
echo ======================================================================
echo                   INICIANDO BASE DE DATOS Y DOCKER
echo ======================================================================
echo.
echo Iniciando WSL...
call :sub_start_wsl
echo.
call :sub_ensure_docker
if errorlevel 1 (
    pause
    goto menu
)
call :sub_start_db
timeout /t 2 >nul
goto menu

:apagar_db
cls
echo Deteniendo contenedor PostGIS...
call :sub_stop_db
timeout /t 2 >nul
goto menu

:encender_backend
cls
echo ======================================================================
echo                   INICIANDO BACKEND SPRING BOOT
echo ======================================================================
echo.
netstat -ano 2>nul | findstr /R ":5432[ ]" | findstr "LISTENING" >nul 2>&1
if errorlevel 1 (
    echo [ADVERTENCIA CRITICA]
    echo No se detecto PostgreSQL escuchando en el puerto 5432.
    echo Debes encender la base de datos con la Opcion [2] o [4].
    echo.
    set /p "CONTINUAR=Deseas intentar arrancar de todos modos? (S/N): "
    if /i not "!CONTINUAR!"=="S" goto menu
)
call :sub_start_backend
timeout /t 3 >nul
goto menu

:apagar_backend
cls
echo Deteniendo Backend Spring Boot (Puerto 8080)...
call :sub_stop_backend
timeout /t 2 >nul
goto menu

:abrir_docker_app
if exist "!DOCKER_APP!" start "" "!DOCKER_APP!"
goto menu

:abrir_web
start http://localhost:8080
goto menu

:abrir_swagger
start http://localhost:8080/swagger-ui.html
goto menu

REM --- Comandos CLI directos ---
:check_status_cli
call :sub_detect_status
echo WSL Subsistema : !WSL_STATUS!
echo Docker Desktop : !DOCKER_STATUS!
echo Base de Datos  : !DB_STATUS!
echo Backend App    : !BACKEND_STATUS!
exit /b 0

:start_all_cli
call :sub_start_wsl
call :sub_ensure_docker
if errorlevel 1 exit /b 1
call :sub_start_db
if errorlevel 1 exit /b 1
call :sub_start_backend
exit /b 0

:stop_all_cli
call :sub_stop_backend
call :sub_stop_db
call :sub_stop_docker_app
call :sub_stop_wsl
exit /b 0

:start_wsl_cli
call :sub_start_wsl
echo WSL iniciado.
exit /b 0

:stop_wsl_cli
call :sub_stop_wsl
echo WSL apagado.
exit /b 0

:start_db_cli
call :sub_start_wsl
call :sub_ensure_docker
if errorlevel 1 exit /b 1
call :sub_start_db
exit /b %errorlevel%

:stop_db_cli
call :sub_stop_db
exit /b 0

:start_backend_cli
call :sub_start_backend
exit /b 0

:stop_backend_cli
call :sub_stop_backend
exit /b 0

REM --- Subrutinas compartidas (sin etiquetas dentro de bloques IF) ---
:sub_detect_status
set "WSL_STATUS=DETENIDO"
tasklist /fi "imagename eq vmmem*" 2>nul | findstr /i "vmmem" >nul 2>&1
if not errorlevel 1 set "WSL_STATUS=ACTIVO [vmmem en ejecucion]"

set "DOCKER_STATUS=DETENIDO"
docker info >nul 2>&1
if not errorlevel 1 set "DOCKER_STATUS=ACTIVO [Motor corriendo]"

set "DB_STATUS=DETENIDO"
netstat -ano 2>nul | findstr /R ":5432[ ]" | findstr "LISTENING" >nul 2>&1
if not errorlevel 1 (
    set "DB_STATUS=EN EJECUCION [Puerto 5432 Activo]"
) else (
    if "!DOCKER_STATUS!"=="DETENIDO" (
        set "DB_STATUS=DETENIDO (Requiere iniciar Docker/WSL)"
    ) else (
        set "DB_STATUS=DETENIDO (Listo para docker compose up)"
    )
)

set "BACKEND_STATUS=DETENIDO"
set "BACKEND_PID="
for /f "tokens=5" %%a in ('netstat -aon 2^>nul ^| findstr /R ":8080[ ]" ^| findstr "LISTENING"') do (
    set "BACKEND_PID=%%a"
    set "BACKEND_STATUS=EN EJECUCION [PID: %%a - Puerto 8080]"
)
exit /b 0

:sub_start_wsl
wsl -e true >nul 2>&1
exit /b 0

:sub_stop_wsl
wsl --shutdown
exit /b 0

:sub_ensure_docker
docker info >nul 2>&1
if not errorlevel 1 (
    echo Motor Docker Desktop ya esta activo.
    exit /b 0
)
if not exist "!DOCKER_APP!" (
    echo [ERROR] No se encontro el ejecutable de Docker Desktop.
    exit /b 1
)
echo Docker Desktop no esta activo. Iniciando aplicacion...
start "" "!DOCKER_APP!"
echo Esperando a que el motor de Docker responda...
set /a intentos=0

:loop_wait_docker
timeout /t 3 >nul
docker info >nul 2>&1
if not errorlevel 1 (
    echo Motor Docker Desktop listo.
    exit /b 0
)
set /a intentos+=1
echo   ...esperando a Docker Desktop [intento !intentos!/25]
if !intentos! lss 25 goto loop_wait_docker
echo [ERROR] Docker Desktop tardo demasiado en iniciar.
exit /b 1

:sub_start_db
echo Levantando contenedor PostGIS con Docker Compose...
docker compose up -d
if errorlevel 1 exit /b 1
echo Esperando a que PostgreSQL acepte conexiones en puerto 5432...
set /a intentos_pg=0

:loop_wait_pg
netstat -ano 2>nul | findstr /R ":5432[ ]" | findstr "LISTENING" >nul 2>&1
if not errorlevel 1 (
    echo Base de datos PostGIS en linea en puerto 5432.
    exit /b 0
)
set /a intentos_pg+=1
if !intentos_pg! geq 15 (
    echo [ERROR] PostgreSQL no respondio en el puerto 5432.
    exit /b 1
)
timeout /t 2 >nul
goto loop_wait_pg

:sub_stop_db
docker compose stop 2>nul
echo Contenedores detenidos.
exit /b 0

:sub_stop_docker_app
taskkill /f /im "Docker Desktop.exe" >nul 2>&1
taskkill /f /im "com.docker.backend.exe" >nul 2>&1
taskkill /f /im "com.docker.proxy.exe" >nul 2>&1
taskkill /f /im "com.docker.build.exe" >nul 2>&1
taskkill /f /im "docker.exe" >nul 2>&1
echo Procesos de Docker finalizados.
exit /b 0

:sub_start_backend
echo Lanzando Spring Boot en ventana separada...
start "AquaRuta VSA - Backend" cmd /k "mvnw.cmd spring-boot:run"
exit /b 0

:sub_stop_backend
set "KILLED_APP=0"
for /f "tokens=5" %%a in ('netstat -aon 2^>nul ^| findstr /R ":8080[ ]" ^| findstr "LISTENING"') do (
    echo Finalizando proceso Java con PID %%a...
    taskkill /f /pid %%a >nul 2>&1
    set "KILLED_APP=1"
)
if "!KILLED_APP!"=="0" echo Backend ya estaba detenido.
exit /b 0

:salir
exit /b 0
