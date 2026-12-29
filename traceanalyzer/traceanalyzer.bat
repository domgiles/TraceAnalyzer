@echo off
rem Any files or folders named are opened straight away. For very large traces, set JAVA_OPTS=-Xmx8g or so.
java %JAVA_OPTS% -jar "%~dp0traceanalyzer.jar" %*
