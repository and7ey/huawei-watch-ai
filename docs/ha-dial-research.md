# Скачивание приложений из Huawei Health App Gallery (.app/.hap)

## Цель
Получить список всех приложений Huawei Health App Gallery (для HarmonyOS 5+) и скачать конкретное приложение (например, HA Dial) в виде `.app`/`.hap` файла на компьютер.

Задача экспериментальная, с основным проектом (голосовой AI-ассистент для Watch GT 6 Pro) не связана.

## Что найдено (реверс Huawei Health APK)

### Базовые URL AppGallery Wear (из `grs_sdk_global_route_config_agwear.json`)
| Регион | appMarketCloudUrl (store) | appMarketRequestUrl (web) |
|--------|---------------------------|---------------------------|
| CN (DR1) | `https://store-drcn.hispace.dbankcloud.cn` | `https://web-drcn.hispace.dbankcloud.cn` |
| Азия (DR2) | `https://store-dra.hispace.dbankcloud.cn` | `https://web-dra.hispace.dbankcloud.cn` |
| Европа (DR3) | `https://store-dre.hispace.dbankcloud.cn` | `https://web-dre.hispace.dbankcloud.cn` |
| RU (DR4) | `https://store-drru.hispace.dbankcloud.ru` | `https://web-drru.hispace.dbankcloud.cn` |

### Health-специфичные прокси (из `grs_app_global_route_config.json`)
- `appMarketRequestUrl`: `https://healthreverseproxy-{zone}.things.dbankcloud.cn/hwmarket`
- `appMarketCloudUrl`: `https://store{1-3}.hispace.hicloud.com/hwmarket`

### Как Huawei Health обращается к AppGallery
Health **не делает прямые HTTP-запросы** к AppGallery. Он делегирует через IPC в приложение AppMarket (`com.huawei.appmarket`), используя:
- `com.huawei.appmarket.framework.coreservice` — ядро AppMarket
- `com.huawei.appgallery.agd.api.AgdApiClient` / `AgdHarmonyServiceApi` — клиент API
- `KitWearBinder` → `getAppMarketList` — получение списка wear-приложений

`getAppMarketList` (smali `nrj.a()`) сначала требует **подключённые часы** (`deviceConnectState == 2`), затем запрашивает список приложений у самих часов по BLE-протоколу. Без совместимых часов этот путь не работает.

## Инструмент: rickytan/hap (haptool)

**Репозиторий:** https://github.com/rickytan/hap — WIP, Go CLI-клиент AppGallery.
Собран локально: `haptool-src/haptool`.

### Эндпоинты

| Эндпоинт | Назначение | Анонимный доступ |
|----------|------------|------------------|
| `POST /hwmarket/api/clientApi` | телефонный каталог AppGallery: `client.front2`, `client.getTabDetail`, `client.appDetailById` | да (нужен `sign` из `front2`) |
| `POST /hwmarket/harmony/client` | HarmonyOS-каталог: `client.getPageDetail`, `client.fetchHarmonyFiles`; `serviceType: 80` = wear-магазин | **нет**, нужна TSMS-подпись устройства |
| `POST web-*/edge/harmony/page-detail` | веб-детали приложения | сейчас возвращает `102` даже для существующих приложений |

### Поток haptool
1. `client.front2` → `sign` + зона (`serviceZone`; по IP из DE выдаётся `NL`, при запросе на `store-drru` — `RU`; haptool по умолчанию получает `CN`).
2. `client.getTabDetail` с `sign` → поиск/категории.
3. `client.appDetailById` → метаданные.
4. `client.fetchHarmonyFiles` → URL `.hap`.
5. GET по подписанному URL.

### Ограничения (проверено)
- `client.fetchHarmonyFiles` на десктопе → HTTP 206, `x-error-code=630102` / `TSMS verify parameters blank.` — подпись запроса привязана к устройству (HUKS + `ucs-appauth`).
- Harmony-каталог (`client.getPageDetail`, поиск через harmony-хост) → `rtnCode=102` / `app is filtered by appInfo` для **любого** id, включая заведомо существующие. Это не «приложение скрыто», а отказ по app-info/TSMS вызывающего.
- Веб-эндпоинт `web-*/edge/harmony/page-detail` сейчас отдаёт `102` глобально (проверено на `com.tencent.mm`, `C5683`, `iotics.huawei`) — сломан/изменён, для проверки bundle name непригоден.
- Итог: скачать HAP анонимно с десктопа нельзя; нужна авторизованная сессия AppGallery на реальном устройстве.

## Что удалось получить без устройства: каталог «умных часов» в телефонном AppGallery

Телефонный AppGallery (Android/`clientApi`) содержит категорию **«智能手表» / “WATCH 3 series”** — список приложений для часов. Она доступна анонимно.

Как добраться:
1. `client.front2` → `sign`.
2. `client.getTabDetail` c `uri=<tabId>` вкладки «分类 / Categories»: `3f8d5e0c095b40cb93c9809b8554856d`.
3. В ответе `tabInfo[]` найти `tabName == "智能手表"`, её `tabId` = `5e0c51ce55c24a549d679345b2335df4`.
4. `client.getTabDetail` c этим `tabId` (страницы 1..N, `maxResults=100`) — вернёт секции («精品», «休闲娱乐», «出行导航», «运动健康», «实用工具») с приложениями.

Признаки watch-приложения в ответе: `ctype: 17`, `hardwareType: 2`, иконки `.../icon144/watch/...`.

Скрипт для выгрузки: `node scripts/appgallery-watch-category.mjs [ru|eu|cn] [--json]`.

Наблюдения:
- В зоне RU — ~36 приложений, в NL — ~19 (без привязки к конкретной модели часов сервер отдаёт ограниченный набор).
- Приложения — легаси для Watch 3/4 (HarmonyOS 3/4), не HarmonyOS 5+.
- HA Dial в этой категории **отсутствует**.

## HA Dial конкретно

- **App:** HA Dial (Home Assistant client), автор efimomax (Maksim Efimov), v1.0.0.
- **Требования:** полный HarmonyOS 5+ (Watch 5, Ultimate; HarmonyOS 6 на Ultimate 2), Watch GT/Fit/D — не поддерживаются.
- **Bundle name нигде не опубликован:** проверены README и весь репозиторий `efimomax/ha-dial-feedback`, сайт `efimomax.de/hadial` (403), privacy policy, темы на community.home-assistant.io и simon42 — только имя «HA Dial» и инструкция «Huawei Health → Devices → часы → AppGallery → поиск».
- **В каталогах не находится:** поиск `HA Dial` / `Home Assistant` / `hadial` в телефонном AppGallery (RU, NL, CN) даёт только посторонние приложения; в watch-категории его нет.
- **Почему:** приложение опубликовано в **wear-магазине HarmonyOS 5+** (`serviceType: 80`), который отдаётся только клиенту AppGallery на часах с валидной устройственной подписью. В телефонном (APK) каталоге и в вебе его нет.
- Прямой ссылки на `.app`/`.hap` не существует — автор прямо пишет: «There is no web link to watch apps in AppGallery».

## Реалистичные пути получить .hap

### Вариант А: совместимые часы (единственный гарантированный)
1. Watch 5 / Ultimate (HarmonyOS 5+) с установленным из AppGallery HA Dial.
2. Включить режим разработчика на часах (`hdc`), затем:
   - `hdc shell bm dump -n <bundle>` — узнать путь установки;
   - вытащить HAP (`hdc file recv`) — на практике каталог `/data/app` требует root, поэтому чаще используют перехват загрузки.
3. Либо перехват HTTPS-трафика часов (Wi-Fi-прокси + mitmproxy/Charles с установкой CA на часы), затем:
   ```sh
   ./haptool capture inspect capture.har
   ./haptool capture download capture.har --entry N --file M -o ha-dial.hap
   ```
   `capture download` проверяет размер, SHA-256, ZIP-структуру и наличие `module.json`.

### Вариант Б: попросить у автора
- GitHub: https://github.com/efimomax/ha-dial-feedback (issues/discussions), e-mail в privacy policy: `efimomax.de@gmail.com`.
- Hobby-проект; автор может дать подписанный `.hap` или debug-сборку.

### Вариант В: HAR с чужого устройства
- Попросить владельца Watch 5/Ultimate снять HAR при установке HA Dial и передать файл (в нём будет подписанный URL, но он может быть одноразовым/привязанным к аккаунту).

## Вывод
1. **Скачать HA Dial с компьютера без совместимых часов нельзя** — приложение живёт только в wear-каталоге HarmonyOS 5+, доступном лишь клиенту AppGallery на часах с TSMS-подписью.
2. **Полный список приложений HarmonyOS 5+** тем же способом недоступен: harmony-эндпоинт (`serviceType: 80`) требует устройственную подпись, анонимно отдаёт `102`.
3. **Что доступно без часов:** телефонный каталог AppGallery и его категория «智能手表» (легаси Watch 3/4, ~20–40 приложений на зону) — этого мало и HA Dial там нет.
4. Для задачи «скачать .hap» практичнее всего связаться с автором; для задачи «изучить каталог» — нужны реальные часы на HarmonyOS 5+ и перехват/`hdc`.

## Лог решений

## 2026-12-04 — Найден рабочий подход к скачиванию .app/.hap из Huawei AppGallery
- **Контекст:** Нужно получить список всех приложений из Huawei Health App Gallery и скачать .app/.hap файл (цель: HA Dial).
- **Решение:** Использовать репозиторий rickytan/hap (haptool) — Go CLI клиент AppGallery API. Эндпоинты: `hwmarket/api/clientApi` (поиск/детали) и `hwmarket/harmony/client?method=client.fetchHarmonyFiles` (получение файлов). Аутентификация через `client.front2` (sign). На десктопе без устройственной TSMS-подписи возвращается 630102 — нужен перехват HAR с реального устройства.
- **Альтернативы:** harmony-watch-assistant/watchapp (не содержат HA Dial, только лайт-часы), реверс DevEco (бесперспективно — DevEco это IDE, не источник AppGallery API).
- **Последствия:** HA Dial не работает на Watch GT 6 Pro (lite OS), но можно скачать файл для архива/изучения. Для списка всех приложений HarmonyOS 5+ — haptool search или перехват каталога.

## 2026-12-04 — Wear-каталог HarmonyOS 5+ недоступен анонимно; телефонная категория часов не содержит HA Dial
- **Контекст:** Проверены все доступные без часов способы найти HA Dial и получить список приложений HarmonyOS 5+.
- **Решение:** Зафиксировать: (1) harmony-эндпоинт AppGallery с `serviceType: 80` — это wear-магазин, он требует устройственную app-info/TSMS-подпись и анонимно отвечает `102 app is filtered by appInfo` на любой id; (2) веб-эндпоинт `edge/harmony/page-detail` сейчас сломан глобально; (3) bundle name HA Dial не опубликован; (4) телефонный AppGallery содержит только легаси watch-категорию Watch 3/4 (`tabId 5e0c51ce55c24a549d679345b2335df4`, `ctype 17`, `hardwareType 2`), HA Dial там нет.
- **Альтернативы:** поиск по bundle name (неизвестен, перебор не даёт отличимого ответа — 102 у всех), смена зоны CN/RU/NL (не помогает), harmony `client.getTabDetail` (метод не поддерживается: «Failed to get path mapping»), подстановка модели RTS-AL00/SOC-AL00 (фильтр не обходится).
- **Последствия:** Для получения HA Dial нужны реальные часы HarmonyOS 5+ (Watch 5/Ultimate) либо помощь автора. Исследование закрыто; основной проект продолжается отдельно.
