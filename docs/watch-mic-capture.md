# Как получить голос с часов на телефон и переиспользовать

Дата: 2026-12-03
Цель: говорить в часы (через штатный AI Voice), а audio забирать на телефоне и
отправлять в свой ИИ, не используя ответы Huawei.

## 1. Короткий ответ

Да, это возможно технически. Huawei Health **уже получает PCM-аудио с микрофона
часов** и отдаёт его в распознавание речи. Если перехватить этот поток на
телефоне, его можно отправить в Gemini/Whisper/Yandex вместо Huawei ASR.

Но есть два условия:

1. **AI Voice на часах должен быть доступен и запускаться** (экран голосового
   ввода, инициализация сессии). Если AI Voice вырезан регионом и не стартует,
   часовой микрофон не отправит аудио — перехватывать будет нечего.
2. **Нужен root + LSPosed/Frida** на телефоне, потому что аудио идёт внутри
   процесса `com.huawei.health` по закрытому BLE-каналу, а не через стандартный
   HFP/SCO, доступный обычному приложению.

Важно: **Huawei ASR/LLM можно полностью игнорировать.** Нам нужен только
исходный PCM из `SpeechRecognizerManager.e`/`ddp.writeAudio`. Если AI Voice UI
запускается на английском, а вы говорите по-русски, встроенное распознавание
Huawei может ошибиться — но наш STT получит исходное аудио и распознает
нормально. Поэтому ограничение «русский не поддерживается» для AI Voice не
блокирует нашу схему, если сам экран голосового ввода открывается и часы шлют
аудио.

Без root остаются обходные пути (HFP-эксперимент, диктофон часов), но они менее
удобны. Ниже — основной путь и альтернативы.

## 2. Что происходит в Huawei Health (по декомпиляции 16.1.6.320)

Цепочка:

```mermaid
sequenceDiagram
    participant W as Watch AI Voice
    participant H as Huawei Health
    participant A as ASR (ML Kit / HiAI)

    W->>H: init TLV (язык, useMlKit, TTS, громкость)
    W->>H: WRITE_AUDIO_MODULE_CONTENT (hex PCM/Opus)
    H->>H: HwVoiceKitManager.c() → am/h
    H->>A: SpeechRecognizerManager.e(byte[]) / ddp.writeAudio(byte[])
    A-->>H: текст
    H-->>W: ответ / TTS
```

Ключевые классы:

- `com.huawei.hwdevice.phoneprocess.mgr.hwvoicekitmgr.HwVoiceKitManager`
  (в dex обфусцирован как `mza`, log-tag `HwVoiceKitManager`).
- `com.huawei.hwdevice.phoneprocess.mgr.hwmlkitmgr.SpeechRecognizerManager`
  — обёртка над HMS `MLAsrRecognizer`.
- `com.huawei.health.baseapi.hiaiengine.HiAiEngineApi` / `ddp`
  — прокси к плагину `PluginHiAiEngine` (HiAI VoiceKit).
- `HwControlLocalAppHelper`, `ScoUtils` — TLV-команды и SCO для TTS.

Где именно появляется аудио:

1. Часы присылают TLV-сообщение типа `WRITE_AUDIO_MODULE_CONTENT` (type 2).
2. `HwVoiceKitManager.c(List<eev>)` складывает hex-строку аудио в `am`/`h`.
3. `af()` / `z()` декодируют hex в `byte[]` и шлют Handler-сообщения 13/7.
4. ML Kit путь: `SpeechRecognizerManager.e(byte[], boolean)` →
   `MLAsrRecognizer.receiveVoiceStream(byte[], boolean)`.
5. HiAI путь: `ddp.writeAudio(byte[])` → `PluginHiAiEngine.writeAudio`.

То есть **точка перехвата — эти два метода**. Формат:

- ML Kit: почти наверняка PCM 16 кГц, 16 бит, моно (ML ASR это ожидает).
- HiAI: `startRecognize(..., "pcm"|"opus")`; формат выбирается флагом `ad`.
  Если приходит Opus, его надо декодировать (libopus) или заставить Health
  использовать PCM.

`boolean` в `e(byte[], boolean)` — не «конец фразы»: в message 13 он всегда
`false`. Конец речи определяем по тишине (RMS) или по таймауту.

## 3. Основной путь: LSPosed-хук

### 3.1. Что нужно

- Pixel с разблокированным bootloader, Magisk/KernelSU, LSPosed (Vector).
- Huawei Health в scope модуля.
- AI Voice на часах запускается (см. чек-лист в §5).
- Наш companion-сервис слушает `127.0.0.1:8766`.

### 3.2. Что хукать

```java
// ML Kit путь
XposedHelpers.findAndHookMethod(
    "com.huawei.hwdevice.phoneprocess.mgr.hwmlkitmgr.SpeechRecognizerManager",
    lpparam.classLoader,
    "e",
    byte[].class, boolean.class,
    new XC_MethodHook() {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            byte[] pcm = (byte[]) param.args[0];
            AudioForwarder.send(pcm);
        }
    }
);

// HiAI путь (ddp — класс в default package)
XposedHelpers.findAndHookMethod(
    "ddp",
    lpparam.classLoader,
    "writeAudio",
    byte[].class,
    new XC_MethodHook() {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            AudioForwarder.send((byte[]) param.args[0]);
        }
    }
);

// формат (pcm/opus), чтобы знать, как декодировать
XposedHelpers.findAndHookMethod(
    "ddp",
    lpparam.classLoader,
    "startRecognize",
    String.class, String.class, String.class,
    new XC_MethodHook() {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            AudioForwarder.setFormat((String) param.args[2]);
        }
    }
);
```

Если класс `ddp` не находится по имени, искать по строке `writeAudio`/`HiAiEngineApi`
в dex или хукать интерфейс `com.huawei.health.baseapi.hiaiengine.HiAiEngineApi`
(реализацию). Версия Health влияет на обфускацию; `SpeechRecognizerManager`
стабильнее.

### 3.3. Передача аудио в companion

В процессе Health нельзя блокировать аудиопоток. Схема:

- singleton `AudioForwarder` с bounded queue (например, 64 чанка);
- отдельный поток-писатель подключается к `127.0.0.1:8766`;
- формат кадра: `WMC1` + seq(4) + flags(4) + len(4) + payload;
- если сокет недоступен/очередь полна — дропать, не блокировать;
- при старте сессии отправить `START` с форматом/частотой, при тишине —
  `END`.

Companion:

- TCP-сервер на loopback;
- буфер до 15–30 с;
- VAD по RMS: 700 мс тишины → конец фразы;
- PCM 16k/16bit/mono → STT (Gemini audio / Whisper / Yandex SpeechKit);
- ответ → уведомление на телефон (Huawei Health зеркалит его на часы) или
  TTS на телефон/часы.

### 3.4. UX

1. Пользователь зажимает нижнюю кнопку часов → открывается AI Voice.
2. Говорит в часы.
3. Health получает аудио; хук копирует PCM в companion.
4. Companion распознаёт и спрашивает Gemini/Alice.
5. Ответ приходит notification'ом на телефон → зеркалится на часы.
6. Опционально: companion играет TTS на динамик часов через SCO.

Плюс: не нужен свой watch app для отображения — хватает системных уведомлений.
Минус: AI Voice UI Huawei тоже может показать свой ответ; его можно игнорировать
или подавить хуком (не отправлять результат обратно на часы).

## 4. Без root: что можно попробовать

### 4.1. Стандартный HFP/SCO

Часы поддерживают Bluetooth-звонки, значит теоретически HFP. Проверить:

- `BluetoothHeadset.getConnectedDevices()` видит часы;
- `isVoiceRecognitionSupported(watch)` == true;
- `startVoiceRecognition(watch)` → `AUDIO_STATE_CONNECTED`;
- `AudioRecord` с `VOICE_COMMUNICATION` + `TYPE_BLUETOOTH_SCO` пишет звук;
- `AudioTrack` с `TYPE_BLUETOOTH_SCO` играет на часы.

Если это работает — root не нужен, и можно сразу делать companion. Но по коду
Health микрофон часов идёт по BLE TLV, а SCO используется для TTS; поэтому
вероятность низкая. Это первый эксперимент, потому что он дешёвый.

### 4.2. Диктофон часов + синхронизация

GT 6 Pro умеет записывать голос встроенным «Диктофоном» и синхронизировать
записи в Huawei Health (Android, Health 17.0.8.351+). Можно:

1. записать вопрос на часах;
2. синхронизировать/экспортировать файл в Health;
3. обработать файл в companion (STT → LLM → ответ).

Плюс: без root и без AI Voice.
Минус: не real-time, несколько ручных шагов; не «ассистент», а «запись → ответ».

### 4.3. Микрофон телефона/гарнитуры

Fallback, который работает всегда: говорите в телефон или BT-гарнитуру, часы —
кнопка и экран. Не то, что хочется, но надёжно.

## 5. Чек-лист: есть ли AI Voice и стартует ли он

На часах:

1. Долгое нажатие нижней кнопки — появляется ли экран голосового ввода?
2. Свайп вправо от циферблата → Assistant·TODAY → есть ли иконка AI Voice?
3. `Settings → Apps → Apps → System processes → AI Voice` — есть ли пункт,
   включён ли?
4. `Settings → Smart assistance → AI Voice` — есть ли меню?
5. Если при запуске появляется предложение загрузить «wearable feature
   package» — согласиться и проверить снова.
6. Версия прошивки: `Settings → About` (нужна свежая, AI Voice появился в
   обновлениях).

Если пункты 1–2 не работают и AI Voice нет в system processes — сначала надо
включить/доставить AI Voice (регион/язык/Huawei ID/прошивка). Без этого хук
бесполезен: часы не начнут сессию и не отправят аудио.

## 6. Риски

| Риск | Влияние | Митигация |
|---|---|---|
| Нет AI Voice на часах | нет аудио | включить/обновить/сменить регион или другой путь |
| Root/LSPosed | гарантия, безопасность, банки | отдельный тестовый телефон/профиль |
| Health обновится | обфускация/методы изменятся | версия-pinning, хуки по сигнатурам |
| PCM/Opus неизвестен | шум вместо речи | hook `startRecognize`, dump и `ffplay` |
| TTS Huawei мешает | два ответа | отключить Broadcast, подавить результат хуком |
| Приватность | голос уходит в облако | локальный STT/LLM, не логировать |

## 7. Следующие шаги

1. Проверить чек-лист AI Voice на часах.
2. Собрать минимальный LSPosed-модуль: hook `SpeechRecognizerManager.e`,
   писать PCM в файл, проверить `ffplay -f s16le -ar 16000 -ac 1`.
3. Если PCM валидный — добавить TCP-форвардер и companion.
4. Параллельно проверить HFP/SCO (вдруг root не нужен).
5. Если AI Voice нет — решить: включать его или использовать диктофон/телефон.

## 8. Источники

- Декомпиляция `huawei-health-16.1.6.320.apk`:
  `HwVoiceKitManager` (`mza`), `SpeechRecognizerManager`, `ddp`,
  `HiAiEngineApi`, `ScoUtils`.
- Android `BluetoothHeadset` (startVoiceRecognition, SCO) —
  https://developer.android.com/reference/android/bluetooth/BluetoothHeadset
- Android Bluetooth mic recording notes —
  https://github.com/jooray/android-bluetooth-microphone
- Huawei Recorder sync (GT 6) —
  https://consumer.huawei.com/cn/support/content/zh-cn16093758/
