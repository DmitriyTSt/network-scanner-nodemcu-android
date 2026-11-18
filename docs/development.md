# Сборка, прошивка и проверка

## Структура

```
nodemcu/   прошивка ESP8266 (PlatformIO, Arduino core 3.1.2)
  lib/netcore/   чистая логика: разбор строк, очередь событий, подсеть (unit-тесты на Mac)
  src/           UART-протокол, Wi-Fi, ARP/ICMP, сканер
android/   приложение (Kotlin, Compose, AGP 9.3.1, Gradle 9.7.1)
  data/          Room (история сетей, устройства, сканы), ScanRecorder, OUI-база; схема — app/schemas
  ui/            экраны (Navigation Compose): главный (плата, Wi-Fi, история сетей), «Сети Wi-Fi», экран сети, карточка устройства
tools/     nmcu.py — хост-клиент протокола для проверки платы с компьютера
```

## Прошивка

Нужен PlatformIO (`brew install platformio`).

```bash
cd nodemcu && pio test -e native
```

```bash
cd nodemcu && pio run -t upload --upload-port /dev/cu.usbserial-210
```

Если esptool падает на первой попытке (`UnsupportedCommandError`), повторите upload: это сбой загрузки стаба, а не прошивки.

Ключевая сборочная опция — `-Wl,--wrap=etharp_input` в `platformio.ini`: без неё плата не видит ARP-ответы (см. `scanning.md`, 4.1).

## Проверка платы с Mac

```bash
python3 -m venv tools/.venv && tools/.venv/bin/pip install -r tools/requirements.txt
```

```bash
tools/.venv/bin/python tools/nmcu.py hello
```

`status`, `scan [--cancel-after N]`, `wifiscan [--cancel]`, `raw '<json>'`, `monitor` — короткие команды. Для Wi-Fi используйте `session --fifo <путь>`: SSID и пароль вводятся в терминале (пароль скрыт и не пишется в лог `--log`), дальше команды `scan`, `scan 2`, `wifiscan`, `status`, `wifi`, `raw <json>`, `quit` пишутся построчно в FIFO.

## Android

```bash
cd android && ./gradlew testDebugUnitTest assembleDebug
```

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Логи протокола (только debug-сборка, пароль заменён на `***`):

```bash
adb logcat -v time NodeMcuBoard:D AndroidRuntime:E '*:S'
```

Телефон удобно подключать к компьютеру по adb через Wi-Fi: USB-порт остаётся свободным для OTG к плате. Выбор «Разрешать всегда» в диалоге USB запоминает приложение по умолчанию для платы; сбросить его можно в «Настройки приложения → Открывать по умолчанию» или переустановкой.

## OUI-база

Производитель по MAC определяется локальной базой `android/app/src/main/assets/oui.tsv` (реестры IEEE MA-L + MA-M + MA-S, строки `PREFIX<TAB>Vendor`). В репозитории она лежит готовой; чтобы обновить, из корня репозитория:

```bash
python3 -I tools/oui_build.py
```

Скрипт скачивает три CSV IEEE (около 6 МБ) во временную папку (`--cache-dir` — другая папка) и пересобирает файл. `--from-dir <папка>` собирает из уже скачанных `oui.csv`, `mam.csv`, `oui36.csv` без сети.
