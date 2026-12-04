# Standalone-приложение: голосовой AI-ассистент на часах

Дата: 2026-12-03
Контекст: HUAWEI WATCH GT 6 Pro (lite wearable), Pixel 10 Pro, без Home Assistant.
Цель: отдельное приложение — нажал кнопку на часах, задал вопрос голосом,
получил ответ ИИ текстом на часах (и голосом, если получится).

## 1. Что реально можно сделать

Ключевое ограничение: **стороннее lite-wearable приложение не имеет доступа к
микрофону часов**. В SDK нет `@system.record`/AudioCapturer, а Huawei Health
получает голос с часов по своему закрытому BLE-каналу (TLV-сообщения), не через
стандартный HFP/SCO. Но если использовать штатный **AI Voice** как UI микрофона,
этот поток можно перехватить на телефоне хуком в Health (root/LSPosed) и отдать
своему ИИ. Подробности — в [watch-mic-capture.md](watch-mic-capture.md).

Варианты ввода:

| Вариант | Кто слушает | Качество | Сложность |
|---|---|---|---|
| **AI Voice + hook Health** | микрофон часов | хорошо, но нужен root | высокая |
| **Телефон** | микрофон Pixel | нормально, если телефон рядом | низкая |
| **Bluetooth-гарнитура** | микрофон наушников | хорошо, телефон в кармане | средняя |
| **Lite-HAP напрямую** | — | недоступно | невозможно |

Практичная схема:

```mermaid
flowchart LR
    W[Watch app<br/>кнопка + экран] -->|HTTP / WearEngine| C[Android companion<br/>foreground service]
    C -->|mic| M[Pixel или BT-гарнитура]
    C -->|STT + LLM| AI[Gemini API /<br/>YandexGPT / Alice AI]
    AI -->|text| C
    C -->|text| W
    C -->|TTS| S[Динамик телефона<br/>или гарнитуры]
```

Часы — пульт и экран. Телефон — уши, рот и мозг. Это единственная схема,
которая не зависит от Huawei AI Voice и не требует root/обхода регионов.

## 2. Компоненты

### 2.1. Watch app (Lite Wearable JS)

Одна страница, минимум памяти:

- большая кнопка **«Спросить AI»**;
- статус: `Готов` / `Слушаю телефон…` / `Думаю…` / `Ошибка`;
- текст ответа, скролл (или постранично, если длинный);
- кнопки **«Ещё раз»** (повторить TTS) и **«Новый вопрос»**;
- история последних 3–5 вопросов/ответов в `@system.storage` (по желанию).

Экран не должен содержать длинных инструкций: 466×466, крупный шрифт,
контрастные состояния.

### 2.2. Android companion

Отдельное приложение на Pixel, не связано с HA:

- foreground service с типом `microphone` (Android 14+ требует
  `FOREGROUND_SERVICE_MICROPHONE` + уведомление);
- локальный HTTP-сервер (NanoHTTPD/Ktor) для watch app;
- запись микрофона (телефон или BT-гарнитура);
- STT: Android `SpeechRecognizer` для PoC, затем Gemini audio / Yandex
  SpeechKit / Whisper;
- LLM: Gemini API или YandexGPT/Alice AI;
- TTS: Android `TextToSpeech` для PoC, затем Gemini/Yandex TTS;
- отправка текста на часы + локальное уведомление о состоянии;
- хранение API-ключей только на телефоне (EncryptedSharedPreferences).

### 2.3. Транспорт часы ↔ телефон

Два варианта, проверять по порядку:

**A. HTTP через phone-proxy (проще).**
`@system.fetch` на часах выполняется на телефоне (через Huawei Health).
Проверить:

1. запустить на телефоне HTTP-сервер на `127.0.0.1:8765`;
2. с часов сделать `GET http://127.0.0.1:8765/ping`;
3. если не работает — `http://<IP-телефона-в-LAN/ZeroTier>:8765/ping`.

Плюсы: без Huawei SDK, без whitelist, быстрый старт.
Минусы: Health может блокировать cleartext/localhost; тогда fallback.

**B. Wear Engine P2P (правильный, но тяжелее).**
`@system.wearengine` на часах + Wear Engine SDK на телефоне. Сообщения ≤1 КБ,
чанки. Требует Huawei-аккаунт разработчика, whitelist пакета и совпадение
fingerprint. В проекте уже есть заметки про WearEngine Bridge — это как раз
про боль с scope. Использовать, если HTTP не взлетел.

### 2.4. Можно ли говорить/слушать в сами часы

Это два разных эксперимента, и их не надо смешивать.

**Микрофон часов (вход).** В Huawei Health голос с часов приходит не по
стандартному HFP/SCO, а по закрытому BLE-каналу: `HwVoiceKitManager` получает
TLV-сообщения `WRITE_AUDIO_MODULE_CONTENT` и отдаёт байты в `MLAsrRecognizer`
или HiAI VoiceKit. Стороннее приложение к этому каналу доступа не имеет.
Стандартный HFP-микрофон часов может быть доступен только во время звонка;
`startVoiceRecognition` скорее всего поднимет системный AI Voice, а не отдаст
сырое аудио.

Но **штатный AI Voice можно использовать как микрофонный UI**, а аудио
перехватить хуком в Health: `SpeechRecognizerManager.e(byte[], boolean)` и
`ddp.writeAudio(byte[])`. Это требует root/LSPosed и работающего AI Voice.
Детали и код — в [watch-mic-capture.md](watch-mic-capture.md). Без root ввод —
телефон или BT-гарнитура.

**Динамик часов (выход).** Health открывает SCO через
`BluetoothHeadset.startVoiceRecognition()` + `AudioManager.setMode(MODE_IN_CALL)`
и проигрывает TTS на часы. Теоретически компаньон может повторить это:
открыть SCO, включить `AudioTrack` с `TYPE_BLUETOOTH_SCO` и проиграть TTS.
Это стоит проверить отдельным тестом — если работает, голосовой ответ будет
звучать на часах, а не на телефоне.

Итого:

| Направление | Вероятность | Как проверить |
|---|---|---|
| Текст на часы | высокая | HTTP/WearEngine + экран |
| TTS на динамик часов | средняя | SCO output + `AudioTrack` |
| Микрофон часов | высокая через hook Health; низкая через HFP | LSPosed hook / SCO-эксперимент |
| Закрытый BLE-канал Health | нулевая для стороннего app | только хук/root |

### 2.5. Протокол (минимум)

```http
POST /v1/ask
Authorization: Bearer <local-token>
{"id":"<uuid>","ts":1730000000}

200 {"ok":true}
```

```http
GET /v1/state?id=<uuid>
Authorization: Bearer <local-token>

200 {
  "state": "listening|thinking|answer|error",
  "q": "распознанный вопрос",
  "a": "ответ",
  "err": "текст ошибки"
}
```

Часы опрашивают `/v1/state` раз в 0.5–1 с, пока не `answer`/`error` или
таймаут 30 с. Ответ длиннее ~900 байт — резать на чанки или отдавать
постранично.

## 3. AI-бэкенд

### Вариант Gemini

- **STT**: либо Android `SpeechRecognizer`, либо отправить аудио в Gemini
  (multimodal audio input) и получить текст/ответ одним запросом.
- **LLM**: Gemini API (Google AI Studio key).
- **TTS**: Gemini TTS или Android TTS.
- Плюсы: один ключ, хорошее качество, поддержка русского.
- Минусы: облако, цена, задержка; ключ нельзя класть на часы.

### Вариант Alice / Yandex

- **STT**: Yandex SpeechKit.
- **LLM**: YandexGPT / Alice AI.
- **TTS**: Yandex SpeechKit.
- Плюсы: лучший русский, знакомый голос.
- Минусы: несколько сервисов/ключей, цена.

Для PoC проще: Android `SpeechRecognizer` + Gemini text + Android TTS.
Для «продакшена»: Gemini audio-in или Yandex SpeechKit.

## 4. UX-поток

1. Пользователь нажимает **«Спросить AI»** на часах.
2. Часы → companion: `POST /v1/ask`.
3. Companion: короткий сигнал/вибрация, статус `listening`; на часах
   «Говорите в телефон».
4. Пользователь говорит в телефон (или гарнитуру).
5. Companion: STT → LLM; статус `thinking`; на часах «Думаю…».
6. Companion: TTS на телефон/гарнитуру; статус `answer`; на часах текст.
7. «Ещё раз» — повторить TTS; «Новый вопрос» — снова `/v1/ask`.

Если телефон в кармане и без гарнитуры — распознавание будет плохим.
Рекомендуется BT-гарнитура: телефон может лежать, микрофон и динамик — в ухе,
часы показывают текст.

## 5. PoC-план

### Этап 1. Транспорт (1–2 дня)

- Android: пустое приложение + foreground service + HTTP `/ping`.
- Watch: страница с кнопкой, `fetch` на `/ping`, показать `ok`.
- Проверить `127.0.0.1`, LAN IP, ZeroTier IP. Зафиксировать рабочий вариант.

### Этап 2. Аудио (1–2 дня)

- Разрешение `RECORD_AUDIO`, foreground service.
- Запись 5 с с микрофона телефона, воспроизведение.
- Проверить запись с BT-гарнитуры (`AudioRecord` + `TYPE_BLUETOOTH_SCO` или
  `SpeechRecognizer` с гарнитурой).
- Проверить SCO output на динамик часов: открыть SCO к часам и проиграть
  короткий TTS/тон через `AudioTrack` с `TYPE_BLUETOOTH_SCO`.
- Отдельный эксперимент: можно ли открыть SCO к часам и получить их микрофон.
  Ожидание: **нет** (Huawei использует закрытый BLE-канал), но проверить стоит.

### Этап 3. STT + LLM (2–3 дня)

- Android `SpeechRecognizer` → текст.
- Gemini API → ответ.
- Показать вопрос/ответ на часах.
- Обработать таймауты, отсутствие сети, ошибки API.

### Этап 4. TTS и полировка (2–3 дня)

- Android TTS на телефон/гарнитуру.
- Кнопка «Ещё раз».
- История, настройки (выбор ассистента, язык, голос).
- Логи без текста вопросов (приватность).

## 6. Риски

| Риск | Влияние | Митигация |
|---|---|---|
| HTTP с часов на телефон блокируется | нет транспорта | Wear Engine P2P |
| Микрофон часов недоступен HAP | нельзя говорить в часы без хука | AI Voice + hook Health (root) или телефон/гарнитура |
| Android убивает foreground service | нет ответа | persistent notification, battery exemption |
| Задержка STT+LLM+TTS | 3–10 с | короткие ответы, streaming, локальный STT |
| Стоимость API | расходы | лимиты, короткие промпты, кэш |
| Приватность | голос уходит в облако | локальный Whisper/TTS, не логировать |
| Ключ API на часах | утечка | ключ только на телефоне |

## 7. Что не делать

- Не пытаться «включить AI Voice» через смену региона: это английский
  ассистент, смена Huawei ID и зависимость от HMS/VoiceKit.
- Не редиректить запросы AI Voice: закрытый HTTPS/протокол, root/MITM,
  и всё равно только погода/будильник.
- Не рассчитывать на микрофон часов у стороннего HAP: его нет в Lite API.
  Если нужен именно голос в часы — использовать AI Voice + hook Health
  ([watch-mic-capture.md](watch-mic-capture.md)), а не пытаться открыть mic из HAP.
- Не тянуть Home Assistant: приложение standalone, HA не нужен.

## 8. Источники

- Huawei Lite Wearable JS API (нет record/AudioCapturer) —
  https://developer.huawei.com/consumer/en/doc/lite-wearable-references/litewearable-audio-js
- Android foreground service microphone —
  https://developer.android.com/develop/background-work/services/fgs/service-types
- Android `SpeechRecognizer` —
  https://developer.android.com/reference/android/speech/SpeechRecognizer
- Gemini API —
  https://ai.google.dev/gemini-api/docs
- Yandex SpeechKit / YandexGPT —
  https://yandex.cloud/ru/docs/speechkit/ , https://yandex.cloud/ru/docs/yandexgpt/
- Wear Engine (lite wearable ↔ phone) —
  https://developer.huawei.com/consumer/en/doc/development/WearEngine-Guides/

## 9. Текущая реализация PoC (декабрь 2026)

Работающий контур (проверен на Pixel 10 Pro + Watch GT 6 Pro):

1. На часах открывается штатный **AI Voice**, пользователь говорит.
2. Плагин `PluginHiAiEngine` в Huawei Health перехватывает PCM
   (16 кГц/16 бит/моно) и шлёт его на `127.0.0.1:8766`
   (`adb reverse` → Mac).
3. `bridge/watch_bridge.py` на Mac режет поток по VAD, сохраняет фразу.
4. **STT локально**: `whisper.cpp` (`whisper-cli`, модель `ggml-small.bin`,
   язык `ru`) — без облака и без гео-ограничений.
5. **LLM**: DeepSeek (`deepseek-chat`, OpenAI-совместимый API).
6. Ответ уходит обратно broadcast'ом
   `am broadcast -a dev.wristai.INJECT -p com.huawei.health`, receiver в
   основном процессе Health вызывает `oae.a(asr, text)` → `serviceId 0x31`
   → текст появляется в UI AI Voice на часах.

Устройство патча APK и сборка — в [health-patch.md](health-patch.md).

### Почему не Gemini

Ключ Gemini рабочий, но из России `generativelanguage.googleapis.com` отдаёт
`400 user location not supported`; нужен VPN/прокси на телефоне или Mac.
Поэтому PoC переведён на DeepSeek, а STT — на локальный whisper.cpp.

### Ограничения

- Телефон и Mac должны быть соединены (`adb reverse tcp:8766 tcp:8766`),
  Health должен быть запущен.
- Инъекция ответа видна в UI AI Voice; на PING-текст часы реагируют только
  когда экран AI Voice активен (это штатное поведение канала 0x31).
- Каждое обновление Health требует полного uninstall/install (см.
  [health-patch.md](health-patch.md), signing keysets Huawei).

## 10. Озвучка ответа на часах (SCO)

Текст в UI — половина задачи; вторая половина — звук **из динамика часов**.
Часы в паре с телефоном работают как HFP hands-free, поэтому звук на них
идёт только по SCO-каналу, и только когда поднят HFP-профиль и часы выбраны
активным устройством.

### 10.1. Почему не приложение

- `BluetoothHeadset.connect()` требует `BLUETOOTH_PRIVILEGED`; у обычного
  приложения (и у Huawei Health) его нет — профиль поднять нечем.
- `AudioManager.startBluetoothSco()` без активного HFP-устройства молча
  направляет звук в динамик телефона.
- `app_process` из-под shell-пользователя имеет `BLUETOOTH_PRIVILEGED`, но
  `AudioTrack` по умолчанию создаётся с attribution `packageName=android`
  (uid 2000) и отклоняется AudioFlinger (`EX_SECURITY`). Лечится
  `AudioTrack.Builder.setContext(shellContext)` — тогда пакет
  `com.android.shell` и трек создаётся.

### 10.2. Компоненты

| Компонент | Роль |
|---|---|
| `speaker/shell/ShellSpeak.java` | Запускается через `app_process` от shell: поднимает HFP, делает часы активным устройством, открывает SCO, качает WAV по HTTP и играет |
| `bridge/watch_bridge.py` | Синтез TTS (`say` + `ffmpeg`), HTTP-раздача WAV на `127.0.0.1:8770`, вызов хелпера |
| `speaker/` (`dev.wristai.speaker`) | Запасной путь: приложение играет WAV само, если хелпер недоступен |
| `adb reverse tcp:8770` | Телефон забирает WAV с Mac |

### 10.3. Поток

```mermaid
sequenceDiagram
    participant W as Часы (AI Voice)
    participant H as Huawei Health (патч)
    participant B as bridge (Mac)
    participant S as ShellSpeak (shell)
    W->>H: PCM 16 кГц
    H->>B: TCP 8766
    B->>B: whisper + DeepSeek
    B->>H: broadcast dev.wristai.INJECT
    H->>W: текст в UI (serviceId 0x31)
    B->>B: say + ffmpeg → WAV, HTTP 8770
    B->>S: app_process ShellSpeak <url>
    S->>S: HFP connect + setActiveDevice
    S->>S: MODE_IN_CALL, startBluetoothSco, setCommunicationDevice
    S->>S: mute mic, play 16 кГц PCM
    S->>W: SCO → динамик часов
```

### 10.4. Команды

```sh
# собрать и залить хелпер (делается из speaker/shell/build.sh)
cd speaker/shell && ./build.sh

# разово: поднять HFP и сделать часы активными
adb shell "CLASSPATH=/data/local/tmp/wristai/shellspeak.dex app_process /system/bin ShellSpeak connect"

# проиграть WAV с bridge
adb shell "CLASSPATH=/data/local/tmp/wristai/shellspeak.dex app_process /system/bin ShellSpeak http://127.0.0.1:8770/test.wav"
```

### 10.5. Обратная связь (эхо)

SCO двусторонний: наш TTS из динамика часов слышен микрофону часов и
возвращается в ASR — и в наш bridge, и в облако Huawei. Поэтому:

- хелпер на время проигрывания делает `setMicrophoneMute(true)`;
- bridge выбрасывает входящий PCM, пока идёт озвучка (окно mute по длине
  WAV + 3 с), и не обрабатывает недописанную фразу при обрыве потока.

### 10.6. Ограничения

- Сначала на экране успевает мелькнуть ответ штатного ассистента Huawei
  (обычно по-английски): наш ответ приходит позже, потому что PCM мы
  получаем только после того, как сессия Huawei закрывает микрофон.
  Убрать мелькание можно только патчем, который подавляет ответ Huawei
  (требует пересборки Health → uninstall → повторный вход и re-pair).
- HFP-профиль телефон держит опущенным, поэтому хелпер поднимает его перед
  каждой озвучкой (~0.5–1 с задержки).
- Громкость — системная `STREAM_VOICE_CALL`, хелпер выставляет максимум.

## 11. Актуальная схема (всё на телефоне)

Разделы 9–10 описывают этап PoC с Mac-мостом. Сейчас цепочка целиком
работает на телефоне:

```mermaid
flowchart LR
    W[Часы: AI Voice] -->|PCM 16k| H[Huawei Health + патч]
    H -->|127.0.0.1:8766| C[WristAI core]
    C -->|Vosk| S[Текст]
    S -->|HTTPS| D[DeepSeek]
    D -->|ответ| C
    C -->|broadcast INJECT| H
    H -->|serviceId 0x31| W
    C -->|TTS WAV, 127.0.0.1:8768| G[ShellSpeak serve]
    G -->|HFP + SCO| W
```

- `core/` — приложение `dev.wristai.core`: VAD, Vosk-small-ru, DeepSeek,
  вставка текста, Android TTS, опция «только текст».
- `speaker/shell/ShellSpeak.java` — демон, запускаемый от `shell`:
  HFP, активное устройство, SCO, проигрывание PCM. Нужен только для голоса.
- `bridge/watch_bridge.py` — исторический Mac-мост, в работе не участвует.

Ключ DeepSeek задаётся в приложении (или файлом в
`Android/data/dev.wristai.core/files/deepseek_key.txt`), в APK не вшивается.

Языковой гейт Huawei обходится подменой локали процесса на `en-GB`
(переключатель `wristai_locale_spoof`) и добавлением `ru_RU` в список
поддерживаемых языков. Подробности — [decisions.md](decisions.md).
