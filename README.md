# Zapret TV

Автономный DPI-обход для Android TV: локальный SOCKS5-прокси **ByeDPI** внутри **VpnService** (без root), стратегии и списки в стиле [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube), автоподбор рабочей стратегии, живой анализатор трафика и самообновление.

> **Для новой сессии разработки:** обязательно прочитайте [`AGENTS.md`](AGENTS.md), [`docs/PROJECT_HANDOFF.md`](docs/PROJECT_HANDOFF.md), [`docs/DEVELOPMENT_WORKFLOW.md`](docs/DEVELOPMENT_WORKFLOW.md) и [`docs/DECISIONS.md`](docs/DECISIONS.md). Это обязательные правила агента, handoff, порядок разработки/релизов и журнал архитектурных решений.

- Пакет: `com.zapret.tv` • Приложение: **Zapret TV**
- `minSdk 24` (Android 7.0) • `targetSdk 34` • `compileSdk 35`
- ABI: `arm64-v8a`, `armeabi-v7a`, `x86_64`
- Интерфейс: русский, полностью управляется пультом (D-pad), без AndroidX/Compose
- APK: `dist/zapret-tv-1.1.0.apk` (подписан release-ключом из `signing/`), пример манифеста обновления: `dist/update.json.example`

## Что умеет

| Экран | Возможности |
|---|---|
| **Главная** | Большая карточка включения/выключения VPN, статус, 4 счётчика (стратегия, сервисы, соединения, блокировки), переходы на все экраны |
| **Сервисы** | Встроенные сервисы-селекторы (YouTube, Discord, Telegram, Google, Cloudflare, соцсети, общий) + свои сервисы (домены/IP). Влияют на приоритет, цели автотеста и теги трафика |
| **Стратегии** | 69 стратегий ByeDPI (64 из ByeDPIAndroid + 5 комьюнити-наборов из byedpi#432, подбор под YouTube), автотест по целям выбранных сервисов, оценки по каждой стратегии, ручной выбор, лучшая выбирается и применяется автоматически |
| **Анализ трафика** | 6 счётчиков, живой журнал соединений (хост, IP, порт, протокол, сервис, статус, трафик, длительность). Статусы: `OK`, `DPI → ОБХОД`, `БЛОКИРОВКА DPI`, `ОШИБКА СЕТИ`, `ПРЕРВАНО`, `АКТИВНО`. По OK — подробности и кнопка запуска автотеста |
| **Обновления** | Проверка и загрузка списков Flowseal, стратегий и целей автотеста ByeDPIAndroid, проверка манифеста APK, загрузка и установка нового APK |
| **Настройки** | DNS, IPv6 в туннеле, автозапуск при загрузке ТВ, автообновление, плановый автотест, таймаут проверки, URL источников, сброс результатов автотеста |

### Как работает обход

1. `VpnService` поднимает TUN-интерфейс (`10.10.10.10/32`, маршрут `0.0.0.0/0`, при желании IPv6 `fd00::1/128` + `::/0`), DNS по умолчанию `1.1.1.1`, сам пакет приложения исключён из VPN.
2. `hev-socks5-tunnel` (нативный, из ByeDPIAndroid) гонит IP-пакеты из TUN в локальный SOCKS5 `127.0.0.1:1080`.
3. `libzapret.so` — ByeDPI с патченной телеметрией: принимает SOCKS5-соединения и применяет выбранную стратегию (фрагментация TLS/HTTP, фейки, десинк и т.д.), обходя DPI.
4. Телеметрия из нативного кода идёт по pipe в Kotlin (`TrafficStore`): новые соединения, SNI-хост, состояние, DPI-детект (редирект / TLS-ошибка / таймаут / ошибка соединения), байты и длительность.

Обход глобальный: на всё соединение применяется **одна** активная стратегия (одна строка параметров ByeDPI). Включённые «Сервисы» задают приоритет при автоподборе, цели автотеста и теги в анализаторе, но не запускают независимые движки/профили для каждого сервиса (для отдельного домена/хоста можно задать своё правило через «Свои сервисы», но это влияет на приоритет/цели, а не создаёт второй параллельный обход).

### Автотест стратегий

- VPN на время теста останавливается; каждая стратегия по очереди поднимается как локальный прокси на `127.0.0.1:10900`.
- Сначала проверяется основная цель (по умолчанию `youtube.com`), при успехе — остальные цели выбранных сервисов параллельно.
- Счёт: `пройдено × 100000 − среднее время (мс)`. Результаты сохраняются в `files/results.json`, лучшая стратегия применяется, VPN возвращается в исходное состояние.
- Таймаут на цель: 1500 / 2200 / 3500 / 5000 мс (Настройки).
- Плановый автотест (каждые 12 ч через `JobScheduler`) выполняется, если VPN выключен; если включён — откладывается до следующего запуска приложения.

### Известные ограничения и статус обхода YouTube

- Локальный desync (ByeDPI) работает против многих провайдеров, но на части провайдеров (в т.ч. в тестах на конкретном ТВ) SNI-блокируют YouTube и пересобирают TLS-поток — тогда ни одна стратегия из списка не помогает, и нужен VPN-туннель (как на ПК с ZoogVPN) либо root+nfqws (на ТВ обычно недоступно).
- Стратегии из комьюнити (byedpi#432) могут помочь на других провайдерах/регионах — они добавлены в список (69) и проверяются автотестом. Если YouTube не открывается на вашем провайдере, запустите автотест и посмотрите, какие стратегии проходят; при желании пришлите провайдер/регион — добавим стратегию.
- QUIC/UDP 443 на части провайдеров не проходит, обход идёт по TCP/TLS.

## Установка на телевизор

```powershell
adb connect <IP-телевизора>:5555
adb install -r dist\zapret-tv-1.1.0.apk
```

Либо скопируйте APK на флешку/через файловый менеджер и установите (разрешите установку из неизвестных источников). После первого запуска нажмите центральную кнопку на карточке питания и разрешите VPN.

- Проверка DPI-обхода возможна только на реальном ТВ/приставке у вашего провайдера: эмулятор подходит лишь для проверки интерфейса, VPN-согласия, запуска движка и SOCKS.
- Для установки самообновления APK нужно разрешение «Установка неизвестных приложений» для Zapret TV.
- **Защита от убийства в фоне:** на многих ТВ (особенно с 1 ГБ RAM) система прибивает VpnService при запуске плеера. В системных настройках — «Батарея»/«Оптимизация» — исключите Zapret TV из оптимизации (или «Без ограничений»). Иначе обход может отваливаться, когда открывается YouTube.

## Сборка из исходников

Требования: JDK 17+ (проверено на JDK 21), Android SDK с платформами 34/35 и build-tools 35.0.0, NDK `27.2.12479018`, CMake `3.22.1`.

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-21"
$env:ANDROID_HOME = "C:\path\to\android-sdk"   # либо путь в local.properties
.\gradlew.bat :app:assembleRelease
```

Готовый APK: `app\build\outputs\apk\release\app-release.apk`.

Проверка без телевизора (Robolectric, JVM): `.\gradlew.bat :app:testDebugUnitTest` — 11 тестовых сценариев: навигация по всем экранам, включение сервисов, выбор стратегии, свои сервисы (добавление/правка/удаление), диалоги настроек и обновлений, анализ трафика и классификация соединений, запуск/остановка VPN через согласие, экран обновлений. Отчёт: `app\build\reports\tests\testDebugUnitTest\index.html`.

CI: `.github/workflows/build.yml` — на каждый push/PR гоняет тесты, lint и собирает подписанный release APK; на тег `v*` прикрепляет APK и `update.json` к GitHub Release.

Структура:

```
app/src/main/
  AndroidManifest.xml
  java/com/zapret/tv/
    MainActivity.kt             навигация (стек экранов), VPN-согласие, установка APK, immersive
    ZapretApp.kt                инициализация контроллера
    core/                       AppController, NativeEngine, ProxySession, StrategyTester, TrafficStore
    data/                       Prefs, ServiceRepository, StrategyRepository, UpdateManager, Models
    services/                   ZapretVpnService, MaintenanceScheduler/JobService, BootReceiver, ApkFileProvider
    ui/                         Ui (тема/палитра), BaseScreen, Dialogs, 6 экранов
  cpp/
    zapret_jni.c                JNI-мост, снимок/восстановление параметров ByeDPI, остановка
    telemetry.c/.h              неблокирующая запись JSON-событий в pipe
    byedpi/                     исходники hufrea/byedpi (MIT) + hooks телеметрии
  jniLibs/<abi>/libhev-socks5-tunnel.so   пребилт из ByeDPIAndroid (3 ABI)
  assets/                       strategies.json, lists/, sites/
app/src/test/                   AppSmokeTest.kt (Robolectric, 11 сценариев)
signing/                        zapret-release.jks + keystore.properties
tools/                          gen_assets.py, gen_strategies.py, make_manifest.py
dist/                           zapret-tv-1.1.0.apk, update.json.example, icon-512.png
.github/workflows/build.yml     CI: тесты, lint, сборка APK, релиз по тегу v*
```

Пересборка встроенных ассетов: `python tools/gen_assets.py` (иконки/баннер) и `python tools/gen_strategies.py`.

> Ключ подписи лежит в `signing/` **и не коммитится** (см. `.gitignore`): он нужен, чтобы обновления устанавливались поверх старой версии. Для публичного CI храните пароль/ключ в GitHub Secrets (и в CI используйте отдельный выгруженный keystore), а в репозитории оставьте только шаблон `signing/keystore.properties.example`. Если планируете публикацию — сгенерируйте новый release-ключ и не храните его в репозитории.

## Самообновление

### Источники содержимого (по умолчанию)

| Что | URL |
|---|---|
| Списки доменов | `https://raw.githubusercontent.com/Flowseal/zapret-discord-youtube/main/lists/` (`list-google.txt`, `list-general.txt`, `list-exclude.txt`, `ipset-exclude.txt`) |
| Стратегии | `https://raw.githubusercontent.com/romanvht/ByeDPIAndroid/master/app/src/main/assets/proxytest_strategies.list` |
| Цели автотеста | `https://raw.githubusercontent.com/romanvht/ByeDPIAndroid/master/app/src/main/assets/` (`proxytest_<name>.sites`) |

Всё скачанное кладётся в `filesDir/` и используется вместо встроенных ассетов; при ошибке сети остаются прежние данные. URL можно переопределить в Настройках.

### Манифест APK

Укажите в Настройках (или на экране «Обновления») URL манифеста. Поддерживаются два формата.

**Собственный JSON:**

```json
{
  "versionCode": 2,
  "versionName": "1.1.0",
  "apkUrl": "https://example.com/zapret-tv-1.1.0.apk",
  "notes": "Что нового: …"
}
```

Обновление предлагается, если `versionCode` больше установленного (или `versionName` новее при равном коде).

**GitHub Releases API:** `https://api.github.com/repos/<owner>/<repo>/releases/latest` — берётся первый `.apk` из `assets[].browser_download_url`, `tag_name` как версия, `body` как описание.

Сгенерировать манифест для уже собранного APK:

```powershell
python tools/make_manifest.py --apk dist\zapret-tv-1.1.0.apk --url https://example.com/zapret-tv-1.1.0.apk --notes "Что нового"
```

Загрузка идёт в `filesDir/updates/update.apk` (проверяется заголовок `PK` и минимальный размер), затем открывается системный установщик через `ApkFileProvider` (`content://com.zapret.tv.apkprovider/update.apk`). Установку пользователь подтверждает сам. Для работы автообновления новая версия должна быть подписана тем же ключом.

## Автообслуживание

- `MaintenanceScheduler` ставит периодическую JobService-задачу (ID 2001, каждые 12 ч, только при сети), если включено автообновление или плановый автотест.
- `MaintenanceJobService` → `AppController.performScheduledMaintenance()`: проверка обновлений, затем плановый автотест (если VPN остановлен; иначе флаг `pendingAutoTest` — тест стартует при следующем открытии приложения).
- `BootReceiver` восстанавливает расписание и запускает VPN при `autoStart` (если разрешение VPN уже выдано).

## Приватность и правовая заметка

Приложение не содержит рекламы и аналитики, не отправляет телеметрию — все соединения обрабатываются локально на устройстве. Используйте DPI-обход только для доступа к ресурсам, к которым у вас есть законный доступ, с соблюдением законодательства вашей страны.

## Поддержать проект

Если приложение помогло — можно поддержать развитие:

- **Для РФ:** [CloudTips — поддержать проект](https://pay.cloudtips.ru/p/a7b39d5d)
- **Для мира:** USDT (TRC-20) и TON — адреса ниже, копируются в один клик:

```
USDT (TRC-20): <адрес>
TON:           <адрес>
```

## Лицензии и благодарности

- [hufrea/byedpi](https://github.com/hufrea/byedpi) — MIT (исходники в `app/src/main/cpp/byedpi/` с добавленной телеметрией).
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) — GPL-3.0 (пребилт `libhev-socks5-tunnel.so` из APK ByeDPIAndroid).
- [romanvht/ByeDPIAndroid](https://github.com/romanvht/ByeDPIAndroid) — GPL-3.0: архитектура VPN-туннеля, набор стратегий, цели автотеста, пребилт hev-socks5-tunnel.
- [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube) — списки доменов и идея стратегий.

Учитывайте GPL-3.0 при распространении бинарников (в частности `libhev-socks5-tunnel.so`).
