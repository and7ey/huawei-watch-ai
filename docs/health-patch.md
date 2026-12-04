# Патч Huawei Health: PCM с часов и вывод ответа в AI Voice

Документ описывает, как устроена модифицированная сборка Huawei Health для
Watch GT 6 Pro (lite OS) и как её пересобрать.

## 1. Зачем

- Забрать голос с микрофона часов, не имея root и не используя Home Assistant.
- Показать ответ ИИ **в штатном экране AI Voice на часах**, а не уведомлением.

## 2. Компоненты патча

| Компонент | Где живёт | Что делает |
|---|---|---|
| `dev.wristai.tee.AudioTee` (plugin) | `PluginHiAiEngine.zip`, dex плагина | `AudioRecordImpl.a([B)I` вызывает `AudioTee.send(pcm)`; PCM 16 кГц/16 бит/моно уходит на `127.0.0.1:8766` (adb reverse → Mac) |
| `dev.wristai.tee.AudioTee` (app) | `classes49.dex` | резервная копия для старого пути `dqb.writeAudio`; на текущей прошивке не используется |
| `dev.wristai.tee.WristAiReceiver` | `classes50.dex` | BroadcastReceiver в **основном** процессе Health; вызывает `Loae.a(asr, text)` |
| Регистрация receiver | `classes.dex` (`HealthApplication.attachBaseContext`) + `classes11.dex` (`Loae.<clinit>`, резерв) | при старте основного процесса регистрирует receiver (в остальных процессах пропускается по `Application.getProcessName()`) |
| Обход проверки плагина | `DynamicApkValidator.b(...)` → `true`, sha/size в `bundle_17.0.10.310_1.0.0.json` | позволяет подменить `PluginHiAiEngine.zip` |
| Обход подписи/security | `HsfSignValidator.d/e` → `true`, `AuthorizationUtils.c` → `true`, `SecurityChecker.e` → `false`, NOP в `libwhiteBoxJniLib.so` | установка и запуск переподписанного APK |

`Loae.a(String asr, String text)` — штатный путь `sendDisplayTextAndAsr`:
собирает `DeviceCommand` с `serviceId = 0x31` и отправляет его на часы через
`HwDeviceMgrInterface.sendDeviceData`.

Важно про имя класса: в dex это класс `oae` в default-пакете, его дескриптор —
`Loae;`, файл — `oae.smali`. Для reflection нужна **бинарная** имя `oae`
(`Class.forName("oae")`), а не `Loae`: `Loae` — это дескриптор, и попытка
загрузить его даёт `ClassNotFoundException: Loae`.

## 3. Почему receiver, а не вызов из плагина

Плагин `PluginHiAiEngine` загружается отдельным `DynamicDelegateClassloader`.
Из него `Class.forName("Loae")` не находит класс (проверено логом
`ClassNotFoundException: Loae`), хотя `classes11.dex` лежит в `base.apk`.
Поэтому инъекция перенесена в основной процесс: receiver загружается
application-класслоадером, который видит `classes11.dex`, и вызывается на
главном потоке (важно: `sendDeviceData` не любит фоновые потоки).

## 4. Доставка ответа

С Mac (PoC):

```sh
adb shell am broadcast -a dev.wristai.INJECT -p com.huawei.health \
  --es asr "текст пользователя" \
  --es text "ответ ассистента"
```

Для проверки без bridge:

```sh
adb shell am broadcast -a dev.wristai.PING -p com.huawei.health
```

Будущее Android-приложение отправляет такой же broadcast явно на
`com.huawei.health` (receiver экспортирован, action свой).

## 5. Сборка

1. `classes.dex`: в `HealthApplication.attachBaseContext` после `invoke-super`
   добавлен вызов `WristAiReceiver.ensureRegistered(p0)` — receiver живёт
   с момента старта основного процесса, а не с первого обращения к `Loae`.
2. `classes11.dex`: в `Loae` добавлен `<clinit>` с
   `WristAiReceiver.ensureRegistered(BaseApplication.getContext())` (резервный
   путь). DEX пересобирается через apktool из «мини-APK» (только манифест +
   этот dex), чтобы не пересобирать весь APK и не потерять патчи `lib/*.so`.
3. `classes50.dex`: `WristAiReceiver.java` → javac → d8 (`--min-api 26`).
4. Базовый APK: `patched-signed8.apk` (содержит все smali-патчи, плагин и
   патченный `libwhiteBoxJniLib.so`); в него добавляются новые
   `classes.dex`, `classes11.dex` и `classes50.dex`.
5. `zipalign -p -f 4`, затем `apksigner sign --v4-signing-enabled false`
   (v4/idsig отключён: рассинхрон v4-подписи ломает `adb install -r`).

Пересобранные dex проверяются семантическим диффом: `dexdump -d` старого и
нового dex, сравнение последовательностей опкодов по каждому методу. Для
`classes.dex` и `classes11.dex` отличие должно быть ровно в одном методе
(`attachBaseContext` / добавленный `<clinit>`), всё остальное — байт-в-байт
по опкодам (так подтверждается, что старые патчи, включая `oab`, на месте).

Готовый файл: `patch/patched-signed10.apk`.

## 6. Лог решений

## 2026-12-04 — Исправлено имя класса для reflection: `oae`, а не `Loae`
- Контекст: receiver падал с `ClassNotFoundException: Loae`, хотя класс лежал
  в `classes11.dex`. Разбор через `DexFile.entries()` показал, что бинарное имя
  класса — `oae`, а `Loae;` — dex-дескриптор (префикс `L` + имя + `;`).
- Решение: `Class.forName("oae")`; в логах `oae found via ...`.
- Альтернативы: прямой smali-вызов из `Loae.<clinit>` (не покрывает момент
  старта); отказ от reflection (класс в default-пакете, из Java не
  импортируется).
- Последствия: инъекция подтверждена на телефоне и эмуляторе
  (`receiver inject ok`).

## 2026-12-04 — Обновление APK поверх невозможно: signing keysets Huawei
- Контекст: после чистой установки обновление тем же сертификатом (и даже
  байт-идентичным APK) падает с `INSTALL_FAILED_UPDATE_INCOMPATIBLE: upgrade
  keys do not match`. `dumpsys package com.huawei.health` показывает
  `KeySets Aliases: keysetnewkey=416, keysetoldkey=417` и
  `Upgrade KeySets: 416, 417` — на устройстве остались keysets от оригинальной
  подписи Huawei, и PMS требует, чтобы обновление было подписано одним из этих
  ключей.
- Решение: ставить каждый билд через полный `adb uninstall` + `adb install
  --no-incremental` (данные, логин и пейринг часов сбрасываются).
- Альтернативы: подписать ключом Huawei (невозможно); очистить keysets (нужен
  root); сменить package name (ломает интеграцию с часами и HMS).
- Последствия: итерации дорогие — проверяем логику на эмуляторе и отдельными
  dex-пробами до установки на телефон.

## 2026-12-04 — Инъекция ответа через BroadcastReceiver в основном процессе
- Контекст: из процесса плагина `Loae` не виден (`ClassNotFoundException`),
  а вызов из фонового потока плагина не гарантирует работу `sendDeviceData`.
- Решение: receiver в `classes50.dex`, регистрируется из `Loae.<clinit>`,
  вызывает `Loae.a(asr, text)` на главном потоке; ответ доставляется
  broadcast'ом `dev.wristai.INJECT`.
- Альтернативы: рефлексия из плагина (не работает — другой classloader);
  вызов `dqb.writeAudio` (на текущей прошивке не используется); LSPosed
  (нужен root).
- Последствия: нужен один финальный reinstall APK; дальше логика ответа
  меняется только в bridge/companion, без переустановки Health.

Статус: уточнено записью от 2026-12-04 «Регистрация receiver на старте
процесса» (основной хук — `HealthApplication.attachBaseContext`).

## 2026-12-04 — Регистрация receiver на старте процесса, а не только в `Loae.<clinit>`
- Контекст: `<clinit>` срабатывает только при первом обращении к `Loae`, то есть
  потенциально уже после голосового запроса; broadcast ответа мог прийти раньше
  регистрации receiver.
- Решение: основной хук — `HealthApplication.attachBaseContext` (вызов
  `WristAiReceiver.ensureRegistered(p0)` сразу после `invoke-super`), `<clinit>`
  в `Loae` оставлен резервным. В непрофильных процессах регистрация
  пропускается по `Application.getProcessName()`.
- Альтернативы: только `<clinit>` (ненадёжный момент срабатывания); статический
  receiver в манифесте (требует правки бинарного манифеста и увеличивает риск
  сломать сборку).
- Последствия: пересобирается ещё и `classes.dex`; изменение проверено
  опкод-диффом (изменён ровно один метод).

## 2026-12-04 — Отключена v4-подпись APK
- Контекст: `adb install -r` даже байт-идентичного APK падал с  `INSTALL_FAILED_UPDATE_INCOMPATIBLE: upgrade keys do not match`, хотя
  сертификат и `signatures:[fba46bfb]` совпадали.
- Решение: подписывать только v1/v2/v3 (`--v4-signing-enabled false`) и
  ставить через `adb install --no-incremental`, без `.idsig` рядом с APK.
- Альтернативы: каждый раз полное удаление (текущий обходной путь).
- Последствия: надеемся на обновление поверх без потери данных; если не
  сработает — полный сброс остаётся единственным путём без root.

Статус: причина не подтверждена — обновление поверх не работает и без v4;
см. запись «Обновление APK поверх невозможно: signing keysets Huawei».

## 2026-12-04 — Озвучка через shell-хелпер, а не через приложение

- Контекст: текст в AI Voice уже выводился, но звук уходил в динамик
  телефона. Причина — HFP-профиль часов опущен, а `BluetoothHeadset.connect`
  требует `BLUETOOTH_PRIVILEGED`, которого у Health и у обычных приложений
  нет. `AudioTrack` из `app_process` дополнительно отклонялся
  AudioFlinger с `EX_SECURITY` (attribution `packageName=android`).
- Решение: отдельный процесс `ShellSpeak` под shell-пользователем
  (`app_process`): поднимает HFP через `IBluetooth.connectAllEnabledProfiles`,
  делает часы активным устройством (`IBluetooth.setActiveDevice`), открывает
  SCO (`MODE_IN_CALL` + `startBluetoothSco` + `setCommunicationDevice`) и
  сам проигрывает WAV. `AudioTrack.Builder.setContext(ctx)` даёт корректный
  attribution `com.android.shell`.
- Альтернативы: привилегированное приложение (нужен root/системная
  подпись — отпадает); A2DP-приёмник на часах (часы анонсируют только
  A2DP Source, 0x110A); `startVoiceRecognition` из приложения (возвращает
  false без `BLUETOOTH_PRIVILEGED`).
- Последствия: озвучка зависит от `adb`-подключения и файла
  `/data/local/tmp/wristai/shellspeak.dex`; после перезагрузки телефона
  `adb reverse` и хелпер нужно поднимать заново. Приложение
  `dev.wristai.speaker` осталось запасным путём.

## 2026-12-04 — Mic mute на время озвучки

- Контекст: SCO двусторонний, TTS из динамика часов попадал в микрофон и
  распознавался как новый вопрос — часы и bridge отвечали параллельно.
- Решение: хелпер включает `setMicrophoneMute(true)` на время проигрывания и
  выключает после; bridge дополнительно игнорирует входящий PCM в окне
  «длина WAV + 3 с» и обрабатывает недописанную фразу при обрыве потока.
- Альтернативы: понижать громкость (не помогает), программный AEC (нет
  доступа к аудиопотоку Huawei).
- Последствия: пока играет ответ, микрофон телефона глушится для всех
  приложений — на время озвучки голосовой ввод недоступен, это ожидаемо.

## 2026-12-04 — Актуальная сборка: `patched-health.apk`

- Пересборка делается скриптом `patch/rebuild.sh`: он reassemble'ит
  `smali_classes11` (включая хуки `oab` и `oaa`) и `classes50`
  (`WristAiReceiver`), заменяет только эти два dex'а в базовом APK,
  выравнивает и подписывает.
- В сборку добавлены: подавление `processTts`, подмена локали на `en-GB`,
  `ru_RU` в `SupportedLanguages`.
- Обновление поверх по-прежнему невозможно: только `uninstall` + install.
