@if (%ADEMPIERE_HOME%) == () (CALL myEnvironment.bat Server) else (CALL %ADEMPIERE_HOME%\utils\myEnvironment.bat Server)
@Title Adempiere Server Stop - %ADEMPIERE_HOME%

@Rem $Id: RUN_Server2Stop.bat,v 1.12 2005/09/06 02:46:16 jjanke Exp $

@IF '%ADEMPIERE_APPS_TYPE%' == 'wildfly' GOTO WILDFLY
@IF '%ADEMPIERE_APPS_TYPE%' == 'tomcat'  GOTO TOMCAT
@IF '%ADEMPIERE_APPS_TYPE%' == 'jetty'   GOTO JETTY
@GOTO UNSUPPORTED

:WILDFLY
@Set NOPAUSE=Yes

@CD %WILDFLY_HOME%\bin
Call jboss-cli.bat --connect command=:shutdown
@GOTO END

:TOMCAT
@Set NOPAUSE=Yes
Call %CATALINA_BASE%/bin/shutdown.bat
@GOTO END

:JETTY
@Set NOPAUSE=Yes
@if exist "%JETTY_HOME%\modules\*.mod" @GOTO JETTY12STOP
Call java -jar %JETTY_HOME%/start.jar jetty.base=%JETTY_BASE% stop.port=7777 stop.key=%ADEMPIERE_KEYSTOREPASS% --stop
@GOTO JETTYSTOPPED
:JETTY12STOP
@Rem Jetty 12: no remote stop listener (stop.port/stop.key removed); stop via PID file
@if exist "%JETTY_BASE%\jetty.pid" @for /f %%p in (%JETTY_BASE%\jetty.pid) do @taskkill /PID %%p /F >NUL 2>&1
@if exist "%JETTY_BASE%\jetty.pid" @del /Q "%JETTY_BASE%\jetty.pid" 2>NUL
:JETTYSTOPPED
@Echo Done Stopping Adempiere Apps Server %ADEMPIERE_HOME% (%ADEMPIERE_DB_NAME%)
@GOTO END

:UNSUPPORTED
@Echo Apps Server stop of %ADEMPIERE_APPS_TYPE% not supported

:END
@Rem Sleep 5
@CHOICE /C YN /T 5 /D N > NUL

@Exit