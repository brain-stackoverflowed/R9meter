@echo off
chcp 65001 >nul
rem R9 Meter 앱을 계속 화면 앞에 띄워 두는 임시 스크립트 (USB DAC 모드 전환 시 앱이 꺼지는 문제 우회)
rem 사용: R9 IP를 아래에 맞게 고친 뒤 더블클릭. 끄려면 창을 닫거나 Ctrl+C.
set R9=172.30.1.13:5555

echo R9 Meter 감시 시작 (%R9%) - 3초마다 확인합니다.
:loop
adb connect %R9% >nul 2>&1
adb -s %R9% shell "dumpsys activity activities | grep mResumedActivity" 2>nul | find "com.r9meter" >nul
if errorlevel 1 (
    echo [%time%] 앱이 앞에 없음 - 다시 띄웁니다
    adb -s %R9% shell am start -n com.r9meter/.MainActivity >nul 2>&1
)
timeout /t 3 /nobreak >nul
goto loop
