# Свой патч Huawei Health

Этот документ — для тех, кто не хочет ставить готовый `patched-health.apk`,
а собирает его сам (руками или ИИ-агентом).

Патч делается для **Huawei Health 17.0.10.310** (targetSdk 35). Для другой
версии номера классов/методов почти наверняка другие — ищите по строкам и
структуре, они указаны ниже.

## Что патчится и зачем

| # | Точка | Что делает патч |
|---|---|---|
| 1 | `dqb.writeAudio([B)V` | отдаёт PCM с микрофона часов в `AudioTee.send` |
| 2 | `HealthApplication.attachBaseContext` | регистрирует receiver в основном процессе Health |
| 3 | `oae.<clinit>` | резервная регистрация receiver |
| 4 | `oab.c(Ljava/lang/String;ZLjava/lang/String;)V` (processTts) | не показывает и не озвучивает ответ штатного ассистента |
| 5 | `oaa.b(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;` | добавляет `ru_RU` в список поддерживаемых языков |
| 6 | `oae.b(Ljava/lang/String;)V` | добавляет `ru-RU` в список языков распознавания, который Health отправляет часам (тег 0x0b) |

Плюс новый dex `classes50.dex` с классом
`dev.wristai.tee.WristAiReceiver` (исходник — `patch/src/dev/wristai/tee/WristAiReceiver.java`).

## Предварительно

- JDK 17+, Android build-tools 36.1.0, apktool 3.0.3.
- Оригинальный `com.huawei.health` APK версии 17.0.10.310.
- Понимание, что установка PATC-APK требует `adb uninstall com.huawei.health`
  и повторного входа в Huawei ID / привязки часов.

## Шаг 1. Разобрать APK

```sh
apktool d health-17.0.10.310.apk -o smali_out
```

Smali-классы лежат в `smali_out/smali_classesN/`. Номера dex-файлов зависят
от сборки; искать нужно по содержимому, а не по номеру.

## Шаг 2. PCM с часов

Найди класс с методом `writeAudio([B)V` — это прокси HiAi TTS, через который
идут аудио-чанки с часов (16 кГц, 16 бит, моно). В `dqb.smali`:

```smali
.method public writeAudio([B)V
    ...
    invoke-static {p1}, Ldev/wristai/tee/AudioTee;->send([B)V
    ...
.end method
```

`AudioTee` (исходник в `patch/src/dev/wristai/tee/AudioTee.java`) шлёт PCM на
`127.0.0.1:8766` и принимает ответ на `127.0.0.1:8767` (JSON-строки).

## Шаг 3. Регистрация receiver

В `HealthApplication.attachBaseContext` сразу после `invoke-super`:

```smali
invoke-static {p0}, Ldev/wristai/tee/WristAiReceiver;->ensureRegistered(Landroid/content/Context;)V
```

Резервный путь — в классе `oae` (дескриптор `Loae;`), которого раньше не было
`<clinit>`:

```smali
.method static constructor <clinit>()V
    .locals 3
    :try_start_0
    invoke-static {}, Lcom/huawei/hwcommonmodel/application/BaseApplication;->getContext()Landroid/content/Context;
    move-result-object v0
    invoke-static {v0}, Ldev/wristai/tee/WristAiReceiver;->ensureRegistered(Landroid/content/Context;)V
    :try_end_0
    goto :goto_0
    :catch_0
    move-exception v0
    const-string v1, "WristAI"
    const-string v2, "clinit register failed"
    invoke-static {v1, v2, v0}, Landroid/util/Log;->e(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I
    :goto_0
    return-void
    .catchall {:try_start_0 .. :try_end_0} :catch_0
.end method
```

Receiver вызывает `Loae.a(asr, text)` — это отправка `DeviceCommand` с
`serviceId 0x31`, которая рисует текст в AI Voice на часах.

## Шаг 4. Подавление ответа Huawei

В `oab.smali` метод `c(String,Z,String)` (в исходниках Huawei — `processTts`)
в самом начале:

```smali
invoke-static {}, Ldev/wristai/tee/WristAiReceiver;->isHuaweiAnswerSuppressed()Z
move-result v0
if-eqz v0, :cond_wristai_show_answer
return-void
:cond_wristai_show_answer
```

Метод получает текст ответа облака и вызывает `Loae.a("", text)` — без патча
на экране успевает мелькнуть английский ответ, а его TTS может говорить
одновременно с нашим.

## Шаг 5. Языковой гейт

Huawei показывает AI Voice только для поддерживаемых языков. В `oaa.smali`
в методе, собирающем `SupportedLanguages`, строка:

```smali
const-string v5, "en_GB-es_ES-fr_FR-de_DE-it_IT-ms_MY-pl_PL-ar_SA"
```

дополняется до `...-ar_SA-ru_RU`.

Второй список — языки распознавания HMS, которые Health шлёт часам тегом
0x0b (`Loae.b(String)`). В начало метода добавь `",ru-RU"`:

```smali
new-instance v0, Ljava/lang/StringBuilder;
invoke-direct {v0}, Ljava/lang/StringBuilder;-><init>()V
invoke-virtual {v0, p0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
const-string v1, ",ru-RU"
invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
move-result-object p0
```

Дополнительно `WristAiReceiver` подменяет `Locale.getDefault()` на `en-GB`
при старте процесса (отключается через
`settings put global wristai_locale_spoof 0`).

## Шаг 6. Собрать dex

`classes11.dex` (все классы основного voice-kit dex) пересобирается
smali-ассемблером из apktool. Готовый инструмент — `patch/tools/Asm.java`:

```sh
JAR=/opt/homebrew/Cellar/apktool/3.0.3/libexec/apktool_3.0.3.jar
javac -cp "$JAR" -d build/asm tools/Asm.java
java -cp "$JAR:build/asm" Asm ../apk/smali_out/smali_classes11 build/classes11.dex 26
```

`classes50.dex` (receiver):

```sh
javac -source 8 -target 8 -classpath "$ANDROID_JAR" -d build/classes \
    src/dev/wristai/tee/WristAiReceiver.java
d8 --lib "$ANDROID_JAR" --min-api 26 --output build/dex50 build/classes/dev/wristai/tee/*.class
```

## Шаг 7. Собрать и подписать APK

Ключ подписи в репозитории не лежит (иначе кто угодно сможет подписать
обновление для твоего Health). Создай свой:

```sh
keytool -genkeypair -keystore patch/wristai.jks -alias wristai \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass wristai123 -keypass wristai123 -dname "CN=WristAI"
```

Пароль/алиас при необходимости поменяй в `patch/rebuild.sh`. Смена ключа
означает, что обновить уже установленный APK поверх нельзя — только
uninstall + install.


Самый безопасный путь — не пересобирать ресурсы (Huawei-обфускация), а
заменить только dex'ы в уже собранном APK:

```sh
cp base.apk work.apk
zip -d work.apk classes11.dex classes50.dex
cp build/classes11.dex build/classes50.dex .
zip -X work.apk classes11.dex classes50.dex
zipalign -p -f 4 work.apk aligned.apk
apksigner sign --ks wristai.jks --ks-key-alias wristai \
    --ks-pass pass:wristai123 --key-pass pass:wristai123 \
    --v4-signing-enabled false --out patched-health.apk aligned.apk
```

`base.apk` — любой предыдущий собранный APK (в репозитории его нет).
Готовый скрипт: `patch/rebuild.sh` (использует `patched-health.apk` как базу).

## Шаг 8. Установка

```sh
adb uninstall com.huawei.health
adb install --no-incremental patched-health.apk
```

Обновление поверх не работает: на устройстве остаются Huawei keysets
(416/417), и PMS требует подпись Huawei. Только полное удаление.

## Как проверять, что не сломали лишнего

Сравнивайте dex до/после на уровне классов и методов:

```sh
dexdump -f old.dex | grep -E "class_defs|method_ids_size"
dexdump -f new.dex | grep -E "class_defs|method_ids_size"
```

Числа должны совпадать (кроме добавленных методов/ссылок). Для точной
проверки снимите `dexdump -d` и сравните последовательности опкодов по
методам — отличаться должен только пропатченный метод.

## Если делаешь это с ИИ-агентом

Дайте агенту этот файл и следующие ориентиры:

- искать методы по строкам `processTts`, `writeAudio`, `BaseApplication`,
  `SupportedLanguages`, а не по именам классов (`oab`, `oae` и т. п.
  меняются от версии к версии);
- после правки smali обязательно пересобрать **весь** dex, а не вставлять
  отдельный класс;
- проверить `class_defs_size`/`method_ids_size` до и после;
- помнить про keysets Huawei: обновление поверх невозможно;
- не публиковать полученный APK публично.

## Файлы в репозитории

| Файл | Что это |
|---|---|
| `patch/src/dev/wristai/tee/AudioTee.java` | PCM-tee и loopback-сервер ответа |
| `patch/src/dev/wristai/tee/WristAiReceiver.java` | receiver: инъекция, подавление, локаль |
| `patch/tools/Asm.java` | сборка dex из smali-дерева |
| `patch/rebuild.sh` | пересборка APK заменой dex'ов |
| `speaker/shell/ShellSpeak.java` | привилегированный демон HFP/SCO |
