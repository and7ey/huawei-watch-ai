# Установка и использование

## Что понадобится

- Телефон на Android (проверено на Pixel 10 Pro, Android 17; нужен стандартный
  Bluetooth-стек Android — на HarmonyOS/EMUI-телефонах может отличаться).
- Часы Huawei с AI Voice (проверено на Watch GT 6 Pro).
- Huawei Health **17.0.10.310** — патч собран именно под эту версию.
- Компьютер с `adb` (для установки; для голоса — ещё и после перезагрузки).
- Ключ DeepSeek: https://platform.deepseek.com → API keys.

> Установка патченного Health **удаляет данные приложения**: вход в Huawei ID
> и привязку часов придётся повторить. Обновление поверх невозможно —
> подпись не совпадает с Huawei.

## Вариант 1. Только текст

Ответ появляется в интерфейсе AI Voice на часах. Звука нет — телефон и часы
молчат, это самый простой и стабильный режим.

1. Скачай из Releases:
   - `patched-health.apk`
   - `wristai-core.apk`
2. Удали штатный Health и поставь патченный:
   ```sh
   adb uninstall com.huawei.health
   adb install --no-incremental patched-health.apk
   ```
3. Открой Health, войди в Huawei ID, привяжи часы (Добавить устройство).
4. Установи приложение WristAI:
   ```sh
   adb install --no-incremental wristai-core.apk
   adb shell pm grant dev.wristai.core android.permission.BLUETOOTH_CONNECT
   adb shell pm grant dev.wristai.core android.permission.POST_NOTIFICATIONS
   adb shell cmd deviceidle whitelist +dev.wristai.core
   ```
5. Открой **WristAI** на телефоне:
   - выбери мозг: **DeepSeek** или **Алиса** (см. ниже);
   - для DeepSeek вставь ключ и нажми «Сохранить ключ»;
   - для Алисы вход не обязателен: работает анонимно;
   - сними галочку «Озвучивать ответ на часах»;
   - нажми «Запустить».
6. На часах открой AI Voice и задай вопрос. Ответ появится текстом.

## Вариант 2. Текст + голос

Дополнительно ответ озвучивается из динамика часов. Звук на часы идёт только
по HFP/SCO, а подключить HFP обычному приложению Android запрещает. Поэтому
нужен маленький демон, запускаемый от пользователя `shell`.

1. Выполни шаги 1–4 варианта 1.
2. В WristAI оставь галочку «Озвучивать ответ на часах».
3. Запусти демон (одна команда):
   ```sh
   adb push shellspeak.dex /data/local/tmp/wristai/shellspeak.dex
   adb shell chmod 644 /data/local/tmp/wristai/shellspeak.dex
   adb shell "CLASSPATH=/data/local/tmp/wristai/shellspeak.dex \
       setsid nohup app_process /system/bin ShellSpeak serve >/dev/null 2>&1 < /dev/null &"
   ```
4. В WristAI нажми «Запустить» — статус покажет «голосовой демон: найден».
5. Открой AI Voice на часах и задай вопрос: текст появится, ответ озвучится.

> Демон живёт до перезагрузки телефона. После перезагрузки повтори шаг 3.
> Если демона нет, приложение само переключается в текстовый режим — в
> динамик телефона звук не уйдёт.

### Как это работает

- Демон поднимает HFP-профиль часов, делает их активным устройством,
  открывает SCO и проигрывает PCM, который присылает приложение.
- На время озвучки демон глушит микрофон, чтобы часы не слышали собственный
  динамик и не начинали второй ответ.

## Кто отвечает: DeepSeek или Алиса

В приложении два независимых переключателя.

### Мозг

| Вариант | Что нужно | Особенности |
|---|---|---|
| **DeepSeek** | ключ DeepSeek | стабильные ответы по-русски, 1–3 предложения |
| **Алиса** | ничего (анонимно) или вход в Яндекс | живой ассистент Яндекса; ответы могут быть краткими («Бот. А что?»), зависит от сервера Яндекса |

- **Анонимно**: Алиса отвечает без входа. Часть персональных сценариев
  (музыка, почта, календарь) недоступна.
- **Со входом**: кнопка «Войти в Яндекс» открывает страницу подтверждения в
  браузере; после подтверждения токен сохраняется на телефоне. Кнопка
  «Выйти» удаляет токен.

Если Алиса недоступна (ошибка сервера/сети), приложение автоматически
пробует DeepSeek — при условии, что ключ DeepSeek задан.

### Голос

| Вариант | Что делает |
|---|---|
| **Наш голос** | Android TTS (русский голос системы) |
| **Голос Алисы** | синтез Яндекса (`TTS/Generate`), работает и для ответов DeepSeek |

Голос Алисы приходит как Ogg/Opus 48 кГц, декодируется на телефоне и играет
через тот же SCO-канал, что и обычная озвучка. Нужен демон (вариант 2).

## Где задать ключ DeepSeek

Три способа, по убыванию удобства:

1. **В приложении** (рекомендуется): WristAI → поле «Ключ DeepSeek» →
   «Сохранить ключ». Хранится в приватных SharedPreferences приложения.
2. **Файлом** (удобно для настройки через adb):
   ```sh
   adb shell "mkdir -p /sdcard/Android/data/dev.wristai.core/files"
   adb push deepseek_key.txt /sdcard/Android/data/dev.wristai.core/files/deepseek_key.txt
   ```
   Приложение читает файл, если ключ не задан в интерфейсе.
3. **При сборке из исходников** — не поддерживается специально: ключ в APK
   не вшивается, чтобы его нельзя было случайно опубликовать.

Ключ никуда не отправляется, кроме `api.deepseek.com`.

## Настройки патча Health

Подавление ответа встроенного ассистента (английская вспышка) включено по
умолчанию. Переключается broadcast'ом:

```sh
adb shell am broadcast -a dev.wristai.SUPPRESS_OFF -p com.huawei.health
adb shell am broadcast -a dev.wristai.SUPPRESS_ON  -p com.huawei.health
```

Языковой гейт: Health показывает AI Voice только для поддерживаемых языков
(английский, испанский, французский, немецкий, итальянский, малайский,
польский, арабский). Патч подменяет локаль процесса на `en-GB` и добавляет
`ru` в список поддерживаемых языков. Отключить подмену локали процесса:

```sh
adb shell settings put global wristai_locale_spoof 0
adb shell settings put global wristai_locale_spoof 1   # вернуть
```

Health также сообщает часам язык телефона и страну для HiAi. По умолчанию
патч отправляет часам `en-GB` (часы могут переключиться на английский — это
цена доступа к AI Voice при русском телефоне). Управление:

```sh
# не подменять язык, синхронизировать реальный язык телефона
adb shell settings put global wristai_watch_language ""

# вернуть en-GB
adb shell settings put global wristai_watch_language en-GB

# если AI Voice всё ещё скрыт — попробовать поддерживаемую страну
adb shell settings put global wristai_country GB

# после изменения переподключить часы (Bluetooth) или перезапустить Health
adb shell am force-stop com.huawei.health
```

Диагностика:

```sh
adb logcat -s WristAI:* | grep -E "watch language|country|locale spoof"
```

## Проверка, что всё работает

```sh
# приложение живо и слушает порт
adb shell "cat /proc/net/tcp6 | grep :223E"

# демон жив (для варианта 2)
adb shell "ps -A | grep app_process"

# тест вставки текста без часов
adb shell am broadcast -a dev.wristai.PING -p com.huawei.health
# в UI AI Voice должен появиться текст "PING: AI Voice injection works."
```

Логи:

```sh
adb logcat -s WristAICore:* WristAI:* WristAIShellSpeak:*
```

## Если что-то не работает

| Симптом | Что делать |
|---|---|
| Нет пункта AI Voice на часах | Проверь, что Health патченный (подавление работает?), выставь `wristai_locale_spoof=1`, перезапусти Health (`am force-stop`), переподключи часы |
| Ответ не появляется | Health должен быть запущен; проверь `am broadcast -a dev.wristai.PING -p com.huawei.health` и лог `WristAI` |
| Ответ есть, звука нет | Демон не запущен или HFP не поднялся: перезапусти демон, проверь `ps -A | grep app_process`; после перезагрузки телефона демон нужно запускать снова |
| Звук из телефона | Такого быть не должно: демон отказывается играть без SCO. Если слышишь телефон — пришли лог `WristAIShellSpeak` |
| В конце «timeout» | Приложение возвращает ответ повторно через 7 и 16 секунд; если таймаут остаётся — пришли лог |
| Мелькает английский ответ | Не установлен патч подавления (старый APK) или выключен `SUPPRESS_ON` |
| Не распознаёт вопрос | Говори ближе к микрофону часов, короче; Vosk-small ограничен, сложные фразы может не понять |

## Откат

```sh
adb uninstall com.huawei.health
# установить штатный Health из AppGallery
adb uninstall dev.wristai.core
adb shell "rm -rf /data/local/tmp/wristai"
```
