# SCO / watch-mic test

Минимальное Android-приложение: проверить, отдаёт ли Huawei Watch GT 6 Pro
микрофон по стандартному Bluetooth HFP/SCO. Если да — root и патч Health не
нужны.

## Сборка

```bash
cd ai/poc/sco-test
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
  /tmp/gradle-dl/gradle-8.11.1/bin/gradle :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Установка

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Проверка

1. Часы подключены к телефону, Bluetooth включён, «Звук вызовов» для часов
   разрешён.
2. Открыть **SCO Test**.
3. **1. Grant permissions** — разрешить микрофон и Bluetooth.
4. **2. Find connected headset** — в логе должны появиться часы и
   `voiceRecognition=true/false`.
5. **3. Open SCO + record 10 s** — приложение откроет SCO и начнёт запись.
   Говори в часы (или просто рядом с ними).
6. Смотреть лог: `SCO state changed`, `setPreferredDevice`, `Recorded ... bytes`,
   `RMS`.
7. Забрать запись:
   ```bash
   adb pull /sdcard/Android/data/dev.wristai.scotest/files/sco_record.wav
   ```
   Прослушать. Если слышен голос — микрофон часов доступен по SCO.
8. **4. Play recorded audio to watch** — проверить, слышно ли воспроизведение
   на динамике часов.
9. **Play 1 kHz tone to watch** — быстрый тест вывода.

## Что означает результат

- `voiceRecognition=true`, SCO connected, в WAV есть голос → HFP/SCO работает,
  можно строить companion без root и патча.
- SCO connected, но WAV тишина/шум → микрофон часов по HFP не отдаётся
  (ожидаемый сценарий: Huawei использует закрытый BLE-канал).
- `startVoiceRecognition=false` или SCO не поднимается → HFP-путь закрыт.

## Логи

```bash
adb logcat -c
adb logcat -v time | grep -E "SCO_TEST|BluetoothHeadset|AudioManager"
```
