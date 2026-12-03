@echo off
cd /d "%~dp0"
javac --release 11 -encoding UTF-8 -d classes src\StudyPet.java || exit /b
jar cfe StudyPet.jar StudyPet -C classes .
echo done. run: java -jar StudyPet.jar
