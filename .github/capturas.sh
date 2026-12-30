#!/bin/bash
set -x
mkdir -p capturas
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am force-stop crm.llamadas.app
adb shell am start -n crm.llamadas.app/.MainActivity
sleep 0.4
adb exec-out screencap -p > capturas/0_inicio.png
sleep 6
adb exec-out screencap -p > capturas/1_arriba.png
adb shell input swipe 540 1800 540 700 600
sleep 1.5
adb exec-out screencap -p > capturas/2_medio.png
adb shell input swipe 540 1800 540 300 300
adb shell input swipe 540 1800 540 300 300
adb shell input swipe 540 1800 540 300 300
sleep 1.5
adb exec-out screencap -p > capturas/3_abajo.png
adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell input swipe 540 1900 540 500 300
sleep 1
adb exec-out screencap -p > capturas/4_icono.png
ls -la capturas
# Prueba de estrés: toques aleatorios dentro de la app y búsqueda de cierres inesperados
adb shell input keyevent KEYCODE_HOME
adb logcat -c
timeout 240 adb shell monkey -p crm.llamadas.app --pct-syskeys 0 --pct-appswitch 0 --throttle 200 -s 42 -v 400 > capturas/monkey.txt 2>&1 || echo "monkey terminado por tiempo" >> capturas/monkey.txt
timeout 30 adb logcat -d -b crash > capturas/crash.txt
timeout 30 adb logcat -d | grep -E "AndroidRuntime|FATAL|crm.llamadas" | tail -200 > capturas/logcat.txt
tail -5 capturas/monkey.txt
wc -l capturas/crash.txt
