@echo off
rem Builds the app on first run (needs a Java 17+ JDK; Maven is downloaded by the wrapper), then starts it.
cd /d "%~dp0"
if not exist target\resilient-payments-0.1.0.jar (
  echo Building the application. The first build downloads dependencies and takes a few minutes...
  call mvnw.cmd -q -DskipTests package || (echo Build failed. & pause & exit /b 1)
)
echo Starting at http://localhost:8080 . Press Ctrl+C to stop.
java -jar target\resilient-payments-0.1.0.jar
pause
