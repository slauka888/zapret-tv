# Zapret TV — план развития (roadmap)

> Источник: исследование ByeDPI/ByeByeDPI, общение с Google AI (режим ИИ в поиске), аналогичные проекты (Waujito/youtubeUnblock, bol-van/zapret, Happ-proxy/happ-android, LeonidYasin/TunXBox, MarkArtemyev/momiji-tv и др.), диагностика на TV (HARTENS HTY-55UHD06B-S2, YaOS, Android 9 API 28, armeabi-v7a, нет root, заблокированный загрузчик).

## Текущий статус (v1.1.0, релиз на GitHub)

### Новые находки от Google AI (декабрь 2026)

#### ICMP Port Unreachable без root (QUIC блокировка)
- **Проблема**: hev-socks5-tunnel не умеет генерировать ICMP. Без ICMP клиенты QUIC ждут таймаута (300 мс – 5 сек) перед фоллбэком на TCP.
- **Решение**: перехват UDP:443 на уровне Kotlin/Java в VpnService. Когда из TUN приходит UDP пакет на порт 443, не передавать его в hev-socks5-tunnel, а сформировать ICMP Destination Unreachable (Type 3, Code 3) и записать обратно в TUN.
- **Реализовано**: `QuicIcmpInterceptor.kt` — функция `intercept()` готова. **НЕ интегрирована** в `ZapretVpnService` (нужен socket pair для проксирования TUN fd).
- **TODO**: интегрировать в `ZapretVpnService` через `ParcelFileDescriptor.createSocketPair()`: один конец — hev-socks5-tunnel, другой — Kotlin-цикл, который фильтрует UDP:443 и передаёт остальные пакеты.

#### Stateful TLS reassembly (современные стратегии)
- **Проблема**: обычный `-s 1` бессилен против ТСПУ, который собирает полный TCP-поток и игнорирует split/disorder.
- **Решение от Google AI / NetFix Mobile**:
  - Агрессивная нарезка со смещением от SNI: `-s 0+s -d 1 -d 3+s -s 6+s`
  - Out-of-order доставка (`-d` / `--disorder`)
  - Фейковый ClientHello с подставным SNI (`-f -1 -n "ya.ru"` или `"www.google.com"`)
  - Подбор TTL (`-t 3..-t 9`)
  - Фейки с малым TTL не требуют root (setsockopt IP_TTL в user-space)
- **Реализовано**: 3 новые стратегии в `strategies.json` (netfix-mobile, netfix-wired, netfix-safe).
- **TODO**: добавить больше стратегий из NetFix (многоступенчатый автоподбор с проверкой реальной загрузки потока, а не только пинга).

#### DNS (DoH/DoT)
- **Проблема**: классический UDP 53 не обрабатывается TCP-логикой десинхронизации. Провайдер может подменять DNS-записи.
- **Решение**: DoH/DoT (dns.google, cloudflare-dns.com).
- **Статус**: НЕ реализовано. В настройках только plain DNS (1.1.1.1, 192.168.1.254 и т.д.).
- **TODO**: реализовать DoH/DoT в VpnService.Builder (addDnsServer с DoH URL) или через локальный DoH-прокси.

#### IPv6 утечки
- **Проблема**: если в VpnService.Builder нет маршрута ::/0, трафик может уходить мимо TUN по IPv6.
- **Реализовано**: в `buildVpnInterface()` есть `builder.addRoute("::", 0)` при `ipv6=true`. Но по умолчанию IPv6 отключён.
- **TODO**: проверить, что при отключённом IPv6 трафик не уходит мимо TUN.

#### hev-socks5-tunnel конфигурация
- **Проблема**: hev-socks5-tunnel не имеет встроенных правил фильтрации портов и ICMP. В YAML только `udp` или `tcp` режимы.
- **Решение**: перехват на уровне Kotlin/Java (см. ICMP Port Unreachable выше) — самый надёжный способ без root.
- **Альтернатива**: модификация C-кода hev-socks5-tunnel (lwIP `icmp_dest_unreach`), но у нас пребилт .so, не исходники.

#### NetFix Mobile (многоступенчатый автоподбор)
- **Проблема**: текущий автотест проверяет только пинг (TCP connect), а не реальную загрузку потока.
- **Решение**: NetFix Mobile проверяет реальную загрузку потока (HTTP GET с проверкой байтов).
- **TODO**: улучшить `StrategyTester.kt` — добавить проверку реальной загрузки (скачать небольшой файл / проверить TLS handshake).

#### DoH/DoT (шифрованный DNS)
- **Статус**: НЕ реализовано.
- **TODO**: добавить в настройки выбор DNS-провайдера (DoH/DoT) и реализовать в VpnService.

---

## Статус реализации (что сделано / что нет)

### ✅ Реализовано
- [x] VpnService + hev-socks5-tunnel + ByeDPI (базовая архитектура)
- [x] 69+3 стратегий в strategies.json (встроенные в APK, не теряются при обновлении)
- [x] Включение/выключение отдельных стратегий (Prefs + UI badge ВКЛ/ВЫКЛ)
- [x] QUIC блокировка через отброс UDP (-U в стратегиях)
- [x] QuicIcmpInterceptor.kt (ICMP Port Unreachable генерация)
- [x] SmartTube one-button download from GitHub latest release
- [x] Proxy-only режим (SOCKS5 без VpnService/TUN)
- [x] Батарейная оптимизация (ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
- [x] Автотест стратегий (TCP connect + пинг)
- [x] Логирование (android.util.Log tags)
- [x] Самообновление APK (SHA-256 проверка)
- [x] CloudTips донат в FUNDING.yml

### ❌ Не реализовано (TODO)
- [x] Интеграция ICMP в ZapretVpnService (IcmpTunnelProxy.kt — AF_UNIX SOCK_DGRAM socket pair, перехват UDP:443, ICMP Type 3 Code 3)
- [x] DoH/DoT клиент (DoHClient.kt — OkHttp, RFC 8484, Cloudflare DoH 1.1.1.1)
- [x] Интеграция DoH в IcmpTunnelProxy (перехват UDP:53, отправка в DoHClient, формирование ответного IP+UDP пакета)
- [ ] DoH/DoT (шифрованный DNS)
- [ ] Многоступенчатый автоподбор с проверкой реальной загрузки потока
- [ ] IPv6 утечки — проверка при отключённом IPv6
- [ ] Per-service стратегии (отдельные профили для YouTube/Discord/Telegram)
- [ ] Белые/чёрные списки доменов
- [ ] Исключение Cloudflare из фрагментации
- [ ] Выживаемость VpnService на TV с 1 ГБ RAM (foregroundServiceType, автозапуск)
- [ ] Вынос VPN в отдельный процесс `:vpn`
- [ ] 16КБ выравнивание нативных библиотек
- [ ] QR-код импорт стратегий с телефона
- [ ] Quick Settings Tile
- [ ] USDT/TON адреса в README (ожидаются от пользователя)
- Репозиторий: https://github.com/slauka888/zapret-tv
- APK: `dist/zapret-tv-1.1.0.apk`, релиз `v1.1.0` с `update.json` и `icon-512.png`
- 69 стратегий в `strategies.json` (все оставлены, даже те что FAIL на этом провайдере)
- LICENSE (GPL-3.0) + THIRD_PARTY_NOTICES.txt добавлены
- `UpdateManager.kt`: обновление APK только по HTTPS + проверка SHA-256 из манифеста
- Чистка репозитория: мусор в корне удалён, скриншоты в `docs/screenshots/`, ключ подписи не в git
- Донат: CloudTips `https://pay.cloudtips.ru/p/a7b39d5d` в `.github/FUNDING.yml` + в настройках приложения
- Proxy-only режим (SOCKS5 без VpnService/TUN) — реализован (коммит df95188)
- Защита от убийства в фоне (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) — реализована

## Не решено главное: YouTube на этом провайдере
- Локальный ByeDPI desync **не пробивает** YouTube на текущем провайдере. Все 69 стратегий — FAIL. DPI полностью пересобирает TLS-поток. Работает только VPN-туннель (пользователь отказывается от ZoogVPN на TV).
- YouTube клиент на ТВ: `com.yandex.tv.ytplayer` (движок Cobalt), официальное приложение YouTube TV не установлено.
- Главная причина: Cobalt агрессивно пытается поднять HTTP/3 (QUIC) на UDP 443 к `*.googlevideo.com`. TCP-десинхронизация ByeDPI не работает с QUIC. Без блокировки QUIC клиент не откатывается на TCP TLS.

## Выводы от Google AI (исследование, ноябрь 2026)
Google AI подтвердил: ни один пункт P0–P2 сам по себе не гарантирует пробив YouTube против жёсткого ТСПУ, но для максимального шанса нужно делать первыми:

1. **Блокировка QUIC/UDP 443** — критично. Без неё QUIC рукопожатие таймаутит (300 мс – 5 сек на домен), что даёт бесконечную буферизацию. На UDP:443 нужно возвращать ICMP Destination Port Unreachable (Type 3, Code 3), а не просто дропать пакеты.
2. **Современные стратегии ByeDPI** — встроенные 64 стратегии из ByeDPIAndroid не содержат комбинаций с TLS Record Split + fake packet (TTL/badsum/md5sig), нужных против современного ТСПУ.
3. **Исключение Cloudflare / CDN и доменные списки** — чтобы desync не ломал вспомогательные запросы.
4. **SmartTube режим** — лучший практический шаг для YaOS и слабого железа. SmartTube имеет нативную поддержку SOCKS5 и встроенное отключение QUIC.
5. **IPv6**: если в VpnService.Builder нет маршрута ::/0, трафик может уходить мимо TUN по IPv6. Нужно перехватывать ::/0 в TUN или отключать IPv6 с ICMPv6 unreachable.
6. **Private DNS / DoT (853/tcp)**: если провайдер подменяет DNS-записи, десинк TCP не поможет без перехвата DNS.

---

## P0 — критично (безопасность, подпись, работа VPN)

### P0-1. Ключ подписи в GitHub Secrets
- `signing/zapret-release.jks` + `keystore.properties` — **не коммитить** (уже в `.gitignore`, в истории git нет).
- Для CI: декодировать keystore из `secrets.KEYSTORE_BASE64` во временный файл, пароли из `secrets.KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`.
- В `app/build.gradle`: если `keystore.properties` отсутствует — подтягивать переменные окружения CI, а не падать с ошибкой.
- Старый ключ считать скомпрометированным (если где-то попадал в публичный доступ) — выпустить новый.

### P0-2. Подпись и верификация обновлений (already partially done)
- `UpdateManager.kt`: скачивание APK только по HTTPS, проверка SHA-256 из манифеста, нет хеша — обновление отменяется.
- `dist/update.json.example` — актуальный пример с `sha256`.
- Релизы только через GitHub Releases, APK не в git.

### P0-3. Утечки IPv6 (критично для YouTube)
- Если в `VpnService.Builder` не добавлен IPv6-маршрут `::/0`, а у провайдера есть IPv6 — трафик к YouTube уйдёт мимо TUN под DPI.
- Нужно либо маршрутизировать `::/0` через TUN, либо блокировать/отбрасывать IPv6 на уровне VPN-интерфейса с возвратом ICMPv6 unreachable.

### P0-4. Порядок teardown / утечки дескрипторов
- При остановке VPN: сначала закрыть `ParcelFileDescriptor` (tunFd) и остановить `hev-socks5-tunnel`, и только потом остановить `libzapret.so` / закрыть pipe телеметрии.
- Иначе possible SIGPIPE в нативном коде, гонки глобального состояния byedpi (`zapret_jni.c`), зависание tunFd.

### P0-5. MITM自我обновления
- `usesCleartextTraffic="false"` в манифесте, запретить `http://` в обновлениях, проверка SHA-256 обязательна.

---

## P1 — архитектура и эксплуатация (приоритет для YouTube)

### P1-4. Блокировка QUIC/UDP 443 по умолчанию в TV-профиле ⭐ САМЫЙ ВЫСОКИЙ ПРИОРИТЕТ
YouTube (Cobalt) уходит в HTTP/3 (UDP 443), где TCP-десинхронизация бессильна.
- Добавить в настройки переключатель "Блокировать QUIC (HTTP/3)".
- В TUN-обработчике/hev-socks5-tunnel на UDP:443 возвращать **ICMP Destination Port Unreachable (Type 3, Code 3)**, а не просто дропать — иначе Cobalt ждёт таймаута QUIC handshake и получается бесконечная буферизация.
- По умолчанию включено для TV-профиля. Клиент откатится на HTTP/2 поверх TCP TLS 1.3 (Happy Eyeballs fallback).
- Поддержка Android 9 (API 28): VpnService должен перехватывать все нужные маршруты,包括 IPv6.

### P1-2. Автотест стратегий + современные техники ByeDPI ⭐ ВЫСОКИЙ ПРИОРИТЕТ
- Режим «до первых N рабочих стратегий» (найти 3 успешные, выбрать самую быструю и остановиться).
- Полный прогон всех 64 — отдельная кнопка «Полный тест».
- `finally`-блок в `StrategyTester.kt` должен гарантированно восстанавливать предыдущую стратегию и перезапускать `ZapretVpnService` при отмене/выходе.
- **Добавить современные пользовательские техники в `libzapret.so` / strategies.json:**
  - TLS Record Split (`--tlsrec`) — нарезка ClientHello на несколько TLS-записей.
  - OOB данные (`--oob`) — urgent-байт TCP (MSG_OOB), сбивающий парсер DPI.
  - Disorder/Split комбинации (`--disorder`, `--split`) с разбиением по границе SNI.
  - Fake-пакеты через IP_TTL / IPV6_HOPLIMIT (`--fake`, `--ttl`).

### P1-1. Per-service vs одна общая стратегия
- В репозитории было заявлено «per-service strategies», а реально — одна общая строка ByeDPI на всё соединение.
- Документация и UI обновлены: применение одной стратегии, «Сервисы» влияют на приоритет, цели автотеста и теги.
- Опционально: динамическая сборка аргументов ByeDPI с `-H` только для включённых сервисов (остальной трафик без модификации).

### P1-7. Белые/чёрные списки доменов
- Российские онлайн-кинотеатры, банки, локальные сервисы — не фрагментировать.
- Раздельные списки: YouTube, Исключения РФ, Не фрагментировать Cloudflare.
- Чтобы локальный desync не ломал вспомогательные запросы и API.

### P1-6. Исключение Cloudflare из фрагментации
- Хосты за Cloudflare идут без фрагментации, иначе соединение замерзает после ~16 КБ. (Пример: GVCoder09/NoDPI4Android.)

### P1-3. Выживаемость VpnService на TV с 1 ГБ RAM
- `ZapretVpnService` как `startForeground` с валидным `NotificationChannel` и `foregroundServiceType="specialUse"` (targetSdk 34).
- Кнопка в настройках: `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (уже сделано).
- Автозапуск по `BOOT_COMPLETED` с проверкой, что разрешение на VPN уже выдано.

### P1-5. SmartTube режим ⭐ ВЫСОКИЙ ПРИОРИТЕТ для YaOS
- SmartTube (`com.teamsmart.videomanager.tv`) имеет нативную поддержку SOCKS5 (127.0.0.1:1080) и встроенное отключение QUIC (Cronet/OkHttp).
- Карточка «Режим для SmartTube (без VPN)» — запускает только `libzapret.so` на `127.0.0.1:1080` в foreground-сервисе, без VpnService/TUN/hev-socks5-tunnel.
- Крупная подсказка с параметрами для SmartTube: SOCKS5, 127.0.0.1, порт 1080.
- Кнопка запуска SmartTube по Intent (`packageManager.getLaunchIntentForPackage(...)`), если установлен на ТВ.
- На ТВ с 1 ГБ RAM (armeabi-v7a) радикально снижает нагрузку на CPU при 4K-потоке и убирает риск убийства сервиса системой.
- Не требует разрешения на VPN (которое на YaOS работает нестабильно).

### P1-8. Proxy-only режим для прошивок без VpnDialogs ✅ УЖЕ СДЕЛАНО
- Готовый SOCKS5-прокси на `127.0.0.1:1080` с отображением локального IP:port в настройках.
- Запускает ByeDPI на `0.0.0.0:1080` (не только `127.0.0.1`), пропускает TUN и hev-socks5-tunnel.
- Подходит для прошивок без диалога подтверждения VPN (YaOS/Яндекс ТВ).

### P1-9. Импорт стратегий по QR-коду с телефона
- Главная боль Android TV — ввод длинных строк с пульта.
- Мини-HTTP сервер на ТВ + QR-код на экране → сканируешь со смартфона → стратегия попадает в приложение за 5 секунд. (Пример: LeonidYasin/TunXBox.)

### P1-10. Вынос VPN в отдельный процесс `:vpn` (отложено до IPC)
- Пока не включать `android:process=":vpn"`: `AppController`, автотест и экран трафика используют внутрипроцессное состояние. Без IPC UI не получает статус VPN и события телеметрии.
- Возвращать отдельный процесс только вместе с явным обменом состоянием, ошибками и телеметрией (Binder или package-scoped broadcasts) и интеграционными тестами. Так изолируются нативные SIGSEGV, не ломая UI.

### P1-11. Выравнивание нативных библиотек 16 КБ
- Для Android 15+ критично. Проверка ELF-выравнивания в CI. (Пример: lolososka/zapret-control-center-android.)

---

## P2 — полировка и доп. возможности

### P2-1. leanback / D-pad интерфейс
- Крупные карточки, явный фокус-бордер, управление с пульта без мелких выпадающих списков. (Пример: LeonidYasin/TunXBox.)

### P2-2. Per-service стратегии (реализовать, а не только описать)
- Разделение обхода по протоколам/сервисам: отдельные пресеты и маршрутизация для видеохостингов vs мессенджеров. (Пример: lolososka/zapret-control-center-android.)

### P2-3. Автообновление списков и стратегий из GitHub
- Загрузка свежих JSON/TXT-пресетов с GitHub + проверка релиза APK через GitHub API с верификацией SHA-256. (Пример: egor-white/zaprett.)

### P2-4. Быстрый переключатель (Quick Settings Tile)
- Плитка в шторке для включения/выключения обхода. (Пример: mark3543634/Zapret-Android.)

### P2-5. Поддержка TON + USDT донатов
- В README блок «Поддержать проект»: CloudTips (уже есть), USDT (TRC-20) и TON адреса — ожидаются от пользователя.

### P2-6. SHA-256 отпечаток сертификата подписи в README
- Чтобы пользователи могли сверять оригинальность APK вне Google Play. (Пример: ByeByeDPI.)

### P2-7. Раздельные APK под armeabi-v7a / arm64-v8a / x86_64
- Уже делается. Добавить 16КБ страницы.

### P2-8. Исследование приложения Happ (Happ — Proxy Utility) — фишечки для Zapret TV
- Happ — клиент на базе Xray-core, требует внешнего прокси-сервера. Не автономный DPI-байпассер.
- Киллер-фича Happ для ТВ — импорт конфигов по QR-коду (LAN-обмен) и 5-значному коду (tv.happ.su) — можно адаптировать под импорт стратегий в Zapret TV.
- Per-App Split Tunneling с пресетами для ТВ — на главном экране быстрые переключатели для популярных ТВ-приложений (YouTube, SmartTube, Rutube, браузеры).

---

## Заблокировано / неактуально сейчас

### Варианты обхода DPI (из Google AI, декабрь 2026)

#### Вариант А (SOCKS5-прокси без VpnService) ✅ РЕАЛИЗОВАН
- ByeDPI запускается как локальный SOCKS5-прокси на `127.0.0.1:1080` без VpnService/TUN
- Переключатель в Настройки → "Режим локального прокси (без VpnService)"
- На главном экране отображается чип "ПРОКСИ" и подсказка для SmartTube: `SOCKS5 127.0.0.1:1080`
- SmartTube настраивается на этот адрес как SOCKS5-прокси (QUIC выключить)
- Обходит проблему склейки TCP-сегментов (Nagle/TSO/GSO) ядром Android на участке TUN→hev→ByeDPI
- Google работает через прокси (HTTP 200). YouTube по-прежнему не открывается — на момент проверки 28.12 предполагалось, что provider stateful TLS reassembly блокирует все локальные desync. **Уточнение 02.01.2027:** гипотеза не подтверждена; на пути Ethernet→ISP прямой TLS к YouTube/googlevideo проходит, а UDP:53 недоступен. Автотест до исправления использовал системный DNS и не проверял googlevideo — см. `docs/DECISIONS.md` от 2027-01-02.
- Файлы: `AppController.startProxy/stopProxy`, `ProxySession`, `DashboardScreen` (индикатор + подсказка SmartTube), `SettingsScreen` (переключатель), `ProxyReceiver` (запуск через adb broadcast)

#### Вариант Б (доработать VpnService цепочку) ✅ ЧАСТИЧНО
- ✅ Блокировка UDP 443 на уровне TUN с ICMP Port Unreachable (IcmpTunnelProxy)
- ✅ TLS Record Splitting (`--tlsrec`) в стратегиях
- ✅ TCP_NODELAY = 1 уже в ByeDPI сокетах (proxy.c:520-525)
- ✅ DoHClient: ответы DoH возвращаются без перезаписи сжатых DNS-записей (AAAA/HTTPS не фильтруются; IPv6 обрабатывается на уровне TUN)
- ✅ Отключение IPv6-маршрутов в TUN (по умолчанию выключено)
- ✅ Блокировка IPv6 пакетов в IcmpTunnelProxy (ICMPv6 No Route / Port Unreachable)
- ✅ DoH через SOCKS5 прокси с перебором Cloudflare/Google/AdGuard и прямым fallback (обход блокировки DoH и сломанной стратегии)
- ✅ TCP/853 (DoT) не дропается, а проксируется через туннель и учитывается в метрике `dotForwarded`
- YouTube не открывался: автотест использовал системный DNS (не резолвил домены YouTube) и не проверял googlevideo; на 02.01.2027 автотест переведён на DoH и проверку googlevideo, добавлена стратегия `direct`. Результат на реальном ТВ ещё не подтверждён.

#### Вариант В (роутер): Запустить zapret/nfqws на роутере с OpenWrt
- Работает на уровне netfilter с сырыми пакетами, TTL и контрольными суммами
- Телевизор получает готовый трафик без дополнительной нагрузки
- ❌ Не реализовано (требует роутер с OpenWrt)

#### Причина разницы ПК vs ТВ (из Google AI)
- Ядро Android склеивает мелкие TCP write() (Nagle/TSO/GSO), уничтожая `--split` и `--disorder`
- Без root SOCK_RAW запрещён, фейковые пакеты (TTL, checksum) невозможны
- Android TV игнорирует DNS из VpnService.Builder, использует зашитый DoH/8.8.8.8 или IPv6 DNS от роутера
- IPv6 трафик уходит мимо TUN

### Новые находки от Google AI (декабрь 2026, продолжение)

#### sing-box (libbox.aar) — альтернатива ByeDPI
- **Рекомендация Google AI**: использовать sing-box (libbox.aar) вместо Xray-core. libbox нативно читает TUN fd из VpnService, поддерживает VLESS, REALITY, XHTTP, Hysteria2, TUIC.
- **Готовый AAR**: Leadaxe/sing-box-lx releases (libbox-1.14.11-lx.62.aar, minSdk 24, все ABI). Скачан и добавлен в app/libs/.
- **Интеграция**: требуется реализация PlatformInterface (openTun, autoDetectInterfaceControl, getInterfaces и т.д.). Это большая задача.
- **TODO**: создать SingBoxVpnService с libbox, конфиг VLESS Reality, управление жизненным циклом.
- **Зависимости**: Go + NDK r27+ для сборки из исходников (или готовый AAR из форка).

#### Stateful TLS reassembly — дополнительные техники
- Разрезка TLS-записи (`-r 1+s`) — разрез прямо внутри SNI
- Out-Of-Band байт (`-o 1` или `-o 25000+s`) — срочные TCP-данные
- Каскадные стратегии (`-Ku -a1 -o1 -r1+s -d1 -s0+s`)
- Отключение QUIC и Post-Quantum (Kyber/ML-KEM) в браузере
- NetFix Mobile — проверяет реальную загрузку чанка видео с googlevideo.com
- YouTube на этом провайдере без VPN не работает (все 69 стратегий FAIL). Блокировка QUIC + современные стратегии + SmartTube режим — основные надежды.
- Root на YaOS невозможен (заблокированный загрузчик), nfqws не применим.

---

## Сохранено в репозитории
- `ROADMAP.md` — этот файл (план развития).
- `LICENSE` (GPL-3.0), `THIRD_PARTY_NOTICES.txt`.
- `dist/update.json.example` — пример манифеста обновления с SHA-256.
- `.github/FUNDING.yml` — CloudTips ссылка.
- `docs/screenshots/` — скриншоты ТВ.
- `.gitignore` — исключает `signing/`, `*.jks`, `build/`, `dist/` (кроме `update.json.example`).