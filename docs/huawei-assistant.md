# AI-ассистент Huawei и Watch GT 6 Pro — исследование

Дата: 2026-12-03
Контекст: standalone-приложение для часов HUAWEI WATCH GT 6 Pro, телефон Pixel 10 Pro (Android, не Huawei).
Вопрос: «На часах нет AI-ассистента. Где он есть, почему у меня нет, можно ли включить?»

## 1. Короткий ответ

1. **Полноценного ИИ-ассистента Celia на GT 6 Pro нет.** Celia как «умный» ассистент
   (вопросы, умный дом, платежи, анализ тренировок) — это функция Huawei-телефонов
   и линии **Watch 6 / Watch 6 Pro** на HarmonyOS 7 (полный набор — в Китае,
   вне Китая доступность зависит от региона и телефона), а не GT-линейки.
2. На GT 6 Pro есть только **базовый AI Voice**: погода, будильник, простые запросы,
   звонки/открытие приложений. Это не ChatGPT-подобный ассистент.
3. AI Voice **регионно-заблокирован**. За пределами Китая он разрешён только для
   языка/региона: English (UK), French (France), Italian (Italy), German (Germany),
   Spanish (Spain), Arabic (Saudi Arabia / Iraq / Egypt / UAE / Jordan / Kuwait),
   Malay (Malaysia), Polish (Poland). **России и русского языка в списке нет.**
4. На Pixel 10 Pro «из коробки» не работает: голосовой тракт часов обслуживает
   `HwVoiceKitManager` внутри Huawei Health, но он опирается на HMS ML ASR /
   HiAI VoiceKit, country code из GRS и Huawei ID. Теоретически с HMS Core и
   британским аккаунтом его можно попробовать поднять, но это английский
   ассистент и смена региона всего аккаунта — практического смысла мало.
5. Декомпиляция Huawei Health это подтвердила: в APK есть `HwVoiceKitManager`
   (SCO-аудио с часов → HMS ML ASR / HiAI VoiceKit → ответ), а
   `com.huawei.vassistant` — отдельное телефонное приложение, на которое Health
   только ссылается. Патчить Health бессмысленно: гейт — country/language +
   Huawei ID + серверный VoiceKit, а не одна галочка.

**Вывод:** на штатный ассистент Huawei рассчитывать нельзя. Для standalone-
приложения голос делает телефонный компаньон (Gemini/Alice), а часы — кнопка и
экран; подробности — в [watch-ai-app.md](watch-ai-app.md).

## 2. Какие «ассистенты Huawei» существуют

| Название | Где живёт | Что умеет | Зависимость |
|---|---|---|---|
| **Celia** (полный) | Huawei-телефоны EMUI/HarmonyOS; Watch 6 / 6 Pro | Вопросы, умный дом, платежи, напоминания, анализ тренировок, интеграция с системой | Только Huawei-телефон; на Watch 6 — HarmonyOS 7 (полный набор — в Китае) |
| **AI Voice** (базовый) | GT 6 / GT 6 Pro, GT 5, FIT и др. | Погода, будильник, звонки, открыть приложение, короткие запросы | Huawei-телефон EMUI 10.1+; для GT 6 заявлен Android 9+, но на практике нужен системный AI Voice/HMS |
| **Assistant·TODAY** | Экран «негатив» на часах (свайп вправо) | Карточки погоды, музыки, тренировок | Не ассистент; может работать без AI Voice |
| **HiVoice / AI Voice APK** | `com.huawei.vassistant`, `com.huawei.hiassistantoversea` | Телефонный голосовой помощник | Системное приложение Huawei, не обычный пользовательский APK |

Важно не путать: «AI Voice» на GT 6 Pro — это **не Celia с Watch 6 Pro**.
Обзоры GT 6 Pro прямо пишут: «AI features are missing» / «kein echter
Sprachassistent»; голосовые команды работают только в отдельных языках и с
Huawei-телефоном.

## 3. Как работает AI Voice на GT 6 Pro

```mermaid
sequenceDiagram
    participant W as Watch GT 6 Pro
    participant H as Huawei Health
    participant V as AI Voice (телефон)
    participant C as Облако Huawei

    W->>W: микрофон, экран голосового ввода
    W->>H: Bluetooth: аудио/команда
    H->>V: deep link / запуск AI Voice
    V->>C: распознавание речи + запрос
    C-->>V: текст/аудио ответ
    V-->>H: результат
    H-->>W: текст/озвучка на часах
```

Следствия:

- Нужен **интернет на телефоне** и приложение AI Voice в фоне. Ошибка
  «No Internet connection. Check the phone's network» — типична.
- Часы не имеют Wi-Fi/LTE (GT 6 Pro), поэтому при iPhone и отсутствии eSIM
  ассистент не получит сеть.
- Озвучка (Broadcast) официально доступна только с Huawei-телефоном EMUI 12+.
- На не-Huawei Android официально обещан Android 9+, но фактически всё упирается
  в наличие системного AI Voice и HMS; на Pixel его нет.

## 4. Почему ассистента нет именно у тебя

### 4.1 Регион и язык

Huawei жёстко связывает три параметра:

1. язык системы телефона;
2. регион системы телефона;
3. страну/регион Huawei ID, под которым выполнен вход в Huawei Health.

Все три должны совпадать и попадать в список поддерживаемых. Для watch-AI-Voice
список узкий (см. п. 1). **Россия + русский язык не поддерживаются**, поэтому
пункт «Smart assistance → AI Voice» просто не показывается.

Важно: гейт привязан прежде всего к телефону и Huawei ID, а не к «региону
покупки часов». Глобальная прошивка GT 6 Pro умеет принять feature package,
но без поддерживаемого языка/страны и Huawei ID Health не запросит его у
сервера. Поэтому VPN сам по себе ничего не меняет: `GRSManager` берёт country
code из окружения/аккаунта, а не из IP.

### 4.2 Телефон

- На Huawei/Honor с EMUI 10.1+ AI Voice предустановлен.
- На Pixel 10 Pro нет ни EMUI, ни системного AI Voice. Huawei Health — обычное
  приложение из APK; сама она голос не распознаёт, а зовёт внешний пакет.
- Sideload `com.huawei.hiassistantoversea` на Pixel, как правило, не даёт
  полноценной интеграции: приложению нужны системные разрешения/подпись и связка
  с Huawei Health, а не только установленный APK (runtime-тест не проводился).

### 4.3 Линейка и прошивка

- GT 6 Pro — lite-wearable на HarmonyOS 6.x (глобальная), не Watch 6 Pro.
- Полный Celia пришёл с HarmonyOS 7 и линией Watch 6; для глобальной/российской
  прошивки GT 6 Pro HarmonyOS 7 с Celia официально не обещан.
- В российском/глобальном firmware GT 6 Pro может отсутствовать сам пакет
  функции AI Voice, даже если язык/регион временно переключить.

### 4.4 AI Voice может быть выключен в системе часов

Официальный сценарий Huawei: если в настройках часов нет «Smart assistance»,
проверить, не отключён ли сам AI Voice:

`Settings → Apps → Apps → System processes → AI Voice → включить`.

После этого пункт `Settings → Smart assistance → AI Voice` должен появиться,
если функция разрешена для региона.

## 5. Можно ли включить

### 5.1 Быстрая проверка (без риска)

1. Обновить прошивку часов и Huawei Health до последних версий.
2. На часах: `Settings → Apps → Apps → System processes → AI Voice` — включить.
3. На часах: `Settings → Smart assistance → AI Voice` — проверить наличие
   «Wake-up button» и «Broadcast».
4. Свайп вправо от циферблата: есть ли на Assistant·TODAY иконка AI Voice.
5. В Huawei Health дать разрешения микрофон/телефон/контакты.
6. Долгое нажатие нижней кнопки: появляется ли экран голосового ввода.

Если пункта 3 нет вообще — это региональный гейт, а не «галочка».

### 5.2 Смена региона (только если телефон Huawei)

Теоретический путь, который может сработать на Huawei-телефоне:

1. Язык системы → English (UK), регион → United Kingdom.
2. Huawei ID → страна/регион United Kingdom (Health → Me → имя → Personal info →
   Country/Region).
3. Перезайти в Health, обновить часы, проверить `Smart assistance → AI Voice`.

Но:

- ассистент будет **английским**, не русским;
- смена страны Huawei ID требует платёжный способ новой страны, аннулирует
  купоны/привязанные карты и меняет регион **всем** устройствам аккаунта;
- Huawei ID можно менять до 20 раз за 90 дней, но это не «просто переключатель»;
- на Pixel нужен HMS Core/VoiceKit; без него `HwVoiceKitManager` не поднимется;
- даже с HMS результат не гарантирован: серверный VoiceKit может отказать,
  а пакет функции на часах — не загрузиться.

### 5.3 Чего делать не стоит

- **Патчить Huawei Health.** Внутри есть `HwVoiceKitManager`, но он опирается
  на HMS/VoiceKit, country code и Huawei ID; патч одного флага не откроет
  серверный маршрут и не создаст пакет функции на часах.
- **Ставить AI Voice APK на Pixel.** Системные разрешения и подпись не
  совпадут; полной интеграции не будет.
- **Перепрошивать часы на китайский/другой регион.** Высокий риск кирпича,
  потери гарантии и платежей; для базового «погода/будильник» это не оправдано.
- **Root + LSPosed для подмены locale.** Может обмануть клиентскую проверку, но
  серверный entitlement и пакет функции на часах всё равно могут отказать;
  хрупко и не рекомендуется.

## 6. Что показала декомпиляция Huawei Health

Артефакт: `apk/huawei-health-16.1.6.320.apk`

- package: `com.huawei.health`
- versionName: `16.1.6.320`, versionCode: `1600106320`
- SHA-256: `b5f6c4250e79a7fca1fd5ea7425ab642fe15c6f16d07f0967ffdd2d42b9c78ae`
- размер: 255.7 MB, 46 dex, ~13 690 файлов

Наблюдения:

1. В `AndroidManifest.xml` есть deep-link на внешний ассистент:
   `huaweiVoice://com.huawei.vassistant/sports`.
2. В строках ресурсов:
   `IDS_hi_ai_voice_title` = «Для голосового помощника и других функций
   требуется пакет функции носимого устройства (%1$s). Загрузить?».
3. Пакет `com.huawei.vassistant` встречается в whitelist аналитики и в карте
   переключателей модулей (`HIVOICE_SWITCH`), но это отдельное телефонное
   приложение, а не единственный движок.
4. **Главное:** в `classes11.dex` есть класс
   `com.huawei.hwdevice.phoneprocess.mgr.hwvoicekitmgr.HwVoiceKitManager`
   (деобфусцирован в `mza`). Он:
   - поднимает SCO-аудио с часов (`ScoUtils`);
   - принимает поток `receiveVoiceStream`, отдаёт его в `MLAsrRecognizer`
     (HMS ML ASR) и/или HiAI VoiceKit (`initKitRecognizeEngine`, `createKit`);
   - получает TTS и отправляет текст/аудио обратно на часы
     (`sendDisplayTextAndAsr`, `HwControlLocalAppHelper`);
   - берёт страну из `GRSManager.getCommonCountryCode()`, язык — из сообщения
     инициализации часов (`mLanguage`), а для зарубежных языков вызывает
     `initServiceRoute()` и передаёт `IssueCountry.countryCode`;
   - использует Huawei ID (`HuaweiIdAuthManager`) для smart-home scope.
5. То есть Health — **не просто транспорт**: в нём есть watch-voice pipeline.
   Но он завязан на HMS/HiAI VoiceKit, country code и Huawei ID, а сам
   ассистент остаётся узким (погода/будильник/звонки/простые запросы), не LLM.
6. Вывод: доступность определяется связкой «поддерживаемый language/country +
   Huawei ID + HMS/VoiceKit + firmware/feature package часов». Это не одна
   галочка и не клиентский флаг, который можно включить патчем.

Как воспроизвести:

```bash
cd ai/apk
shasum -a 256 huawei-health-16.1.6.320.apk
apktool d --no-src -f -o decoded_res huawei-health-16.1.6.320.apk
grep -n 'vassistant' decoded_res/AndroidManifest.xml
grep -n 'IDS_hi_ai_voice' decoded_res/res/values/strings.xml \
  decoded_res/res/values-ru/strings.xml
```

Ограничения:

- анализировалась версия 16.1.6.320 (APKMirror отдал её как доступную; 17.0.10.300
  скачать не удалось из-за Cloudflare). Для GT 6 нужна 17.0.8.300+, но класс
  `HwVoiceKitManager` и привязка к country/language/Huawei ID сохраняются и в
  более новых версиях по публичной документации;
- runtime-тесты на Pixel/часах не проводились (не устанавливали APK и не меняли
  настройки устройства);
- Huawei может изменить список стран/языков и поведение в новых прошивках.

## 7. Что это значит для standalone-приложения

- Штатный AI Voice нельзя использовать как «бесплатный голосовой фронт»:
  он не даёт произвольных ответов ИИ и не работает на Pixel/в РФ.
- Полный Celia недоступен на GT 6 Pro в принципе; это не вопрос настройки.
- Микрофон часов недоступен стороннему lite-приложению, поэтому голосовой
  ввод делает телефонный компаньон (или BT-гарнитура), а часы — пульт и экран.
- Реалистичная схема: watch app ↔ Android companion ↔ Gemini/Alice;
  без Home Assistant. Детали — в [watch-ai-app.md](watch-ai-app.md).
- Обход регионального гейта Huawei не нужен и не стоит затрат: он всё равно
  не даст произвольных ответов ИИ.

## 8. Источники

- HUAWEI Support: AI Voice (Voice assistant) on your HUAWEI watch —
  https://consumer.huawei.com/en/support/content/en-us16066731/
- HUAWEI Support: Failed to enable the voice assistant on my HUAWEI watch —
  https://consumer.huawei.com/en/support/content/en-us15784191/
- HUAWEI Support: Issues of launching the voice assistant on my watch —
  https://consumer.huawei.com/en/support/content/en-us15818740/
- HUAWEI Support (RU/BY): Функция AI Voice на часах HUAWEI —
  https://consumer.huawei.com/by/support/content/ru-ru16066731/
- HUAWEI Support: AI Voice supported countries/regions (phone) —
  https://consumer.huawei.com/en/support/content/en-us15919057/
- HUAWEI Support: Celia supported countries/regions —
  https://consumer.huawei.com/en/support/content/en-us00977131/
- HUAWEI Support: Change the country/region of your HUAWEI ID —
  https://consumer.huawei.com/en/support/content/en-us16069403/
- HUAWEI WATCH GT 6 / GT 6 Pro user guide (AI Voice, Assistant·TODAY) —
  https://teamplush.by/wp-content/uploads/2026/02/huawei-watch-gt-6-gt-6-pro-user-guide-atm-b19b29ksu-b1903en-us-5_compressed.pdf
- HUAWEI WATCH GT 6 Pro (RU) — https://consumer.huawei.com/ru/wearables/watch-gt6-pro/
- PhoneArena, Huawei Watch GT6 Pro review (cons: AI features are missing) —
  https://www.phonearena.com/reviews/huawei-watch-gt6-pro-review_id7671
- Notebookcheck, Huawei Watch 6 Pro review (Celia only with Huawei phone) —
  https://www.notebookcheck.net/Huawei-Watch-6-Pro-Space-Edition-review-Luxury-meets-health.1425263.0.html
- iXBT, обзор Watch 6 Pro (Celia в России, но не на GT 6 Pro) —
  https://www.ixbt.com/mobile/huawei-watch-6-pro-review.html
- Huawei Central, Watch 6 series with wrist AI assistant —
  https://www.huaweicentral.com/huawei-watch-6-series-goes-official-in-china/

## 9. Итоговая рекомендация

Для связки **GT 6 Pro + Pixel 10 Pro + Россия** штатный ассистент Huawei
недоступен, и включать его обходными путями нецелесообразно. Для standalone-
приложения нужен свой компаньон на телефоне: микрофон → STT → Gemini/Alice →
текст на часы. AI Voice Huawei в этой схеме не участвует.
