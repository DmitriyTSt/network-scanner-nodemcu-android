# Сборка, прошивка и проверка

## Структура

```
nodemcu/   прошивка ESP8266 (PlatformIO, Arduino core 3.1.2)
  lib/netcore/   чистая логика: разбор строк, очередь событий, подсеть, DNS/mDNS, NBSTAT, SSDP, потоковый XML, таблица портов, HTTP-ответ, TLS ClientHello и сертификат (unit-тесты на Mac)
  src/           UART-протокол, Wi-Fi, ARP/ICMP, сканер, Enricher (rDNS, mDNS, NetBIOS, SSDP/UPnP, WS-Discovery)
android/   приложение (Kotlin, Compose, AGP 9.3.1, Gradle 9.7.1)
  data/          Room (история сетей, устройства, сканы, имена/сервисы/атрибуты), ScanRecorder, OUI-база, распознавание; схема — app/schemas
  ui/            экраны (Navigation Compose): главный (плата, Wi-Fi, история сетей), «Сети Wi-Fi», экран сети, карточка устройства, порты; переходы — NavTransitions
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

`status`, `scan [--cancel-after N] [--full] [--hint IP[/MAC]] [--cancel-stage ЭТАП]`, `ports IP [--profile popular|range|all] [--from A --to B] [--mac M] [--cancel-after N] [--cancel-stage service_probe] [--busy]`, `wifiscan [--cancel]`, `raw '<json>'`, `monitor` — короткие команды. Для Wi-Fi используйте `session --fifo <путь>` (`--log` указывается до `session`): SSID и пароль вводятся в терминале (пароль скрыт и не пишется в лог), дальше команды `scan`, `scan 2`, `scan full`, `scan full hint=192.168.0.250/66:00:00:00:00:01 stage=mdns`, `ports 192.168.0.7 --profile all`, `wifiscan`, `status`, `wifi`, `raw <json>`, `quit` пишутся построчно в FIFO. Итог скана печатает наблюдения `device_info` по источникам и `done.stats`.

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

## Правила распознавания

Тип и модель устройства определяются локально по `android/app/src/main/assets/recognition_rules.json` (формат — `scanning.md` §8). Правило добавляется в файл; порядок важен только при равной уверенности. Unit-тест `RecognitionTest` проверяет, что файл разбирается, `id` уникальны, а `type` — из списка `DeviceType`.

## Сервисы портов

Подписи открытых портов — `android/app/src/main/assets/service_rules.json`: `ports` (номер → подпись) и `products` (регулярное выражение по HTTP Server/title/realm и CN/O сертификата → продукт). Набор «популярные порты» живёт в прошивке (`nodemcu/lib/netcore/src/port_table.cpp`, по строке на порт); при его изменении поднимите `kPopularPortsVersion` и обновите `data/PopularPorts.kt` — `PopularPortsTest` проверяет совпадение.

## OUI-база

Производитель по MAC определяется локальной базой `android/app/src/main/assets/oui.tsv` (реестры IEEE MA-L + MA-M + MA-S, строки `PREFIX<TAB>Vendor`). В репозитории она лежит готовой; чтобы обновить, из корня репозитория:

```bash
python3 -I tools/oui_build.py
```

Скрипт скачивает три CSV IEEE (около 6 МБ) во временную папку (`--cache-dir` — другая папка) и пересобирает файл. `--from-dir <папка>` собирает из уже скачанных `oui.csv`, `mam.csv`, `oui36.csv` без сети.

## Скриншоты для README

Скриншоты в `docs/screenshots/` сняты на выдуманной сети. Demo-режим есть только в debug-сборке: `android/app/src/debug/.../demo/`. `DemoData` записывает в Room в памяти наблюдения в том же виде, в каком их присылает прошивка. Дальше они проходят через настоящие `EnrichmentParser`, OUI-базу и правила распознавания. `DemoActivity` рисует обычные экраны без платы.

На эмуляторе (если подключено несколько устройств, задайте `ANDROID_SERIAL`) установите debug-сборку, затем включите чистый статус-бар:

```bash
adb shell settings put global sysui_demo_allowed 1 && adb shell am broadcast -a com.android.systemui.demo -e command enter && adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1200 && adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false && adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 -e fully true -e mobile hide
```

Для каждого экрана (`home`, `network`, `device`) откройте его и после загрузки (несколько секунд, пока читается OUI-база) снимите скриншот:

```bash
adb shell am start -S -n ru.dmitriyt.nodemcunetscanner/.demo.DemoActivity --es screen network
```

```bash
adb exec-out screencap -p > docs/screenshots/network.png
```
