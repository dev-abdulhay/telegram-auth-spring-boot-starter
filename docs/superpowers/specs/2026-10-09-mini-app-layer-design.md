# Mini App layer — дизайн

- **Проект:** `telegram-auth-spring-boot-starter`
- **Релиз:** `0.5.0` → **`0.6.0`** (minor, обратно совместимый)
- **Дата:** 2026-10-09
- **Источник:** задача «Mini App layer — telegram-auth-spring-boot-starter» (Claude Docs), доработана в обсуждении

---

## 1. Цель

Второй способ входа — через Telegram Mini App — и приём номера телефона вне
логин-сессии, чтобы приложение (магазин) могло запрашивать телефон при оформлении
заказа без выхода в чат.

Принципы:

- Всё opt-in: `telegram.mini-app.enabled=true`. Flow `/start <token>` не меняется.
- Один `approveHandler` на все входы — бот и Mini App дают один и тот же `TelegramUserInfo`.
- Транспорт — long-polling; вебхуки не трогаем.
- Библиотека не знает про корзины, заказы и гостевые сессии — только identity и телефон.
- Библиотека по-прежнему **не выдаёт своих токенов**: сессию приложения выдаёт
  `approveHandler` хоста (payload).

## 2. Решения, принятые в обсуждении

| # | Вопрос | Решение |
|---|---|---|
| D1 | Как идентифицировать пользователя на `/miniapp/*` после входа | Заголовок `Authorization: tma <initData>`, валидируется на каждом запросе |
| D2 | Браузер → Mini App (`start_param`) | `start_param` = raw-токен **существующей** auth-сессии (`POST /session`). Mini App подтверждает её; браузер получает результат через существующий `/session/{token}/poll`. `hostRef` берётся как сейчас — server-side через `hostRef(request)` при `POST /session`. Отдельного `hostRef` из `start_param` нет |
| D3 | Анти-фишинг для D2 | Number matching (`codeConfirmation`) — в Mini App, тем же `ConfirmCodeGenerator` |
| D4 | Боты | Основной модуль + white-label tenant-боты по `botId` (`TenantBotRegistry`) |
| D5 | Обязательный телефон | `requireContact=true` → `approveHandler` не вызывается, пока нет телефона; ответ `phoneRequired: true` |
| D6 | Телефон из Mini App | Быстрый путь: подписанный контакт из `requestContact` → `POST /miniapp/phone`. Гарантированный путь: контакт приходит боту → `StandaloneContactHandler` → `/miniapp/phone/wait` |
| D7 | TTL `initData` | Два TTL: `login-ttl` (вход / подтверждение сессии) и `request-ttl` (прочие запросы с заголовком) |
| D8–D12 | `botId`-заголовок, лимит `wait`, идемпотентность, логи, ошибки хендлера | см. §8 |

`requireApproval` к Mini App не применяется: пользователь сам открыл приложение в
своём Telegram, отдельное «это вы?» не нужно. `codeConfirmation` применяется только
к D2 (там есть второе устройство — браузер).

## 3. initData — что это и как валидируется

Когда Telegram открывает Mini App, он кладёт на страницу `Telegram.WebApp.initData` —
query-string: `user` (JSON), `auth_date`, `start_param`?, `query_id`?, `signature`?,
`hash`. Строка не меняется, пока Mini App открыт.

**`MiniAppInitDataValidator`** (stateless, токен передаётся аргументом):

1. Парсит query-string (URL-decode значений). Пустая строка / нет `hash` → invalid.
2. `data_check_string` = все поля **кроме `hash`** (поле `signature` остаётся),
   отсортированы по ключу, `key=value`, разделитель `\n`.
3. `secret = HMAC_SHA256(key="WebAppData", data=botToken)`;
   `expected = hex(HMAC_SHA256(key=secret, data=data_check_string))`.
   Сравнение constant-time (`MessageDigest.isEqual`).
4. `auth_date` ≤ now + 30s (clock skew) и `now - auth_date ≤ ttl`.
5. Результат: `MiniAppInitData(TelegramUserInfo user, String startParam, Instant authDate, String queryId)`.
   `user.phone` = null (initData телефона не содержит).

Ошибки — `MiniAppInitDataException(reason)` с `reason ∈ {EMPTY, MALFORMED, BAD_HASH, EXPIRED}`;
наружу — всегда 401 без деталей.

Тот же HMAC-алгоритм проверяет подписанный контакт (§6.1): это тоже query-string с
`hash`, поэтому валидатор имеет общий метод `verify(query, botToken, ttl)` →
`Map<String,String>`, а `validateInitData` / `validateContact` — тонкие обёртки.

## 4. Резолвинг бота (D4)

`MiniAppBotResolver` возвращает `MiniAppBot(long botUserId, String token, AbstractSessionService<U,S> sessions, AbstractTelegramUserService<U> users, TelegramBotModule module)`:

- Нет `botId` → модуль контроллера (`module.getBotToken()`).
- Есть `botId` (тело `botId` или заголовок `X-Telegram-Bot-Id`) и он ≠ `module.getBotUserId()` →
  `TenantBotRegistry.sessionServiceFor(botId)` + токен этого tenant-модуля.
  Нет такого tenant / white-label выключен → 401 (не 404 — не раскрываем, какие боты есть).
- Поддельный `botId` проваливает HMAC → 401.

Если в `TenantBotRegistry` нет доступа к user-service / module tenant'а — добавить
`Optional<TenantBot> tenantFor(long botUserId)` (решается в плане по фактическому коду).

## 5. REST API — `AbstractMiniAppAuthController<U,S>`

Хост наследует и помечает `@RestController @RequestMapping(prefix)`, как
`AbstractTelegramAuthController`. Регистрируется только при `telegram.mini-app.enabled=true`
(контроллер — хостовый, проверка флага — в конструкторе/`@PostConstruct` с понятной ошибкой).

| Эндпоинт | Аутентификация | Вход | Выход |
|---|---|---|---|
| `POST /miniapp/session` | `initData` в теле, `login-ttl` | `{ initData, botId? }` | см. 5.1 |
| `GET /miniapp/me` | `tma`-заголовок, `request-ttl` | — | `{ telegramId, hasPhone, phone? }` |
| `POST /miniapp/phone` | `tma`-заголовок | `{ contact }` — подписанная строка | см. 6.1 |
| `GET /miniapp/phone/wait?timeout=15` | `tma`-заголовок | — | см. 6.2 |
| `POST /miniapp/claim` | `tma`-заголовок, `login-ttl` | `{ token }` (= `start_param`) | см. 7 |
| `POST /miniapp/claim/confirm` | `tma`-заголовок, `login-ttl` | `{ token, code }` | см. 7 |

### 5.1 `POST /miniapp/session`

1. Валидация `initData` (`login-ttl`) → 401 при ошибке.
2. `users.register(telegramId, null, firstName, …)` — upsert, телефон не трогается.
   BLOCKED → 403 `{ error: "blocked" }`.
3. `requireContact=true` (у flow этого бота) и телефона нет →
   `200 { status: "PHONE_REQUIRED", hasPhone: false, startParam }`, `approveHandler` **не** вызывается.
   Фронт получает телефон (§6) и повторяет `POST /miniapp/session`.
4. Иначе `approveHandler(info, ctx{ip, ua, hostRef=null, channel=MINI_APP})` →
   `200 { status: "APPROVED", payload, hasPhone, startParam }`.

`startParam` возвращается как есть — если он похож на токен сессии, фронт показывает
экран подтверждения и вызывает `/miniapp/claim` (§7). Сама сессия при этом не трогается.

Каждый вызов `/miniapp/session` вызывает `approveHandler` заново (каждое открытие
Mini App = новый вход). Payload не сохраняется в БД — нет строки сессии.

## 6. Телефон вне логин-сессии

### 6.1 Быстрый путь — `POST /miniapp/phone` (D6)

`Telegram.WebApp.requestContact(cb)` в актуальном `telegram-web-app.js` передаёт во
второй аргумент `{ status: "sent", response: "<query-string>", responseUnsafe }`,
где `response` = `contact=<json>&auth_date=…&hash=…` с той же HMAC-подписью.
**Это не задокументировано на core.telegram.org** (официально callback отдаёт только
boolean), поэтому путь — дополнительный, не единственный.

- Валидация `tma`-заголовка → user. Валидация `contact` через `verify(…, request-ttl)`.
- `contact.user_id == initData.user.id`, иначе 403.
- `users.register(…, phone)` (нормализация — убрать ведущий `+`, как в `DefaultAuthFlow`).
- publish `PHONE_LINKED` (after commit) — чтобы параллельный `wait` тоже завершился.
- `200 { hasPhone: true, phone }`. Невалидная подпись → 401; фронт падает на §6.2.

### 6.2 Гарантированный путь — бот + `wait`

Контакт приходит боту обычным сообщением `contact`, pending-логина нет.

**`StandaloneContactHandler`** (по одному на модуль, ставится при `enabled=true`):

- Срабатывает, когда пришёл `contact`, а pending-логина для `from.id` нет.
- Чат приватный (группы молча отбрасываются), `contact.user_id == from.id`
  (иначе — сообщение `CONTACT_NOT_OWN`, как сейчас).
- Пользователь по `telegramId`: есть → `register(…, phone)`; нет → создаётся только
  при `create-user-on-contact=true`, иначе игнор + лог debug.
- BLOCKED → не трогаем.
- Publish `PHONE_LINKED` после commit; ответ в чат `contact-saved-text`
  (по умолчанию из `FlowMessages`, uz/ru/en: «Номер сохранён, вернитесь в приложение»).

**Подключение к single-slot `onContact`:**

- `DefaultAuthFlow` с `requireContact=true` держит слот. В `onContact`, когда
  pending-логина нет: если у модуля есть `StandaloneContactHandler` → делегирует ему,
  иначе → `fallback` (как сейчас).
- `requireContact=false` → `DefaultAuthFlow` слот не держит; handler сам занимает
  `onContact` при регистрации.
- Хост, который сам занял `onContact`, получает `IllegalStateException` на старте
  с понятным сообщением (существующее поведение `claimSlot`).
- Новое в API модуля: `TelegramBotModule.setStandaloneContactHandler(Consumer<JsonNode>)` /
  `getStandaloneContactHandler()` (package-friendly, документируется как SPI).

**`GET /miniapp/phone/wait?timeout=15`** — по образцу `/session/{token}/poll`:

- `timeout` ограничен `phone-wait-max-timeout` (30s).
- Телефон уже есть → сразу `200 { hasPhone: true, phone }`.
- Иначе `DeferredResult`: subscribe на ключ `phone:<botUserId>:<telegramId>`,
  затем повторная проверка БД (закрывает гонку subscribe/commit), unsubscribe в `onCompletion`.
- `PHONE_LINKED` → `200 { hasPhone: true, phone }`; таймаут → `200 { hasPhone: false }`.
- Лимит одновременных `wait` на пользователя (D9) → `429`.
- Ограничение: ожидание в памяти JVM (как `/poll`); при репликах — внешний `AuthEventBus`.

**`AuthEvent`**: новый `Type.PHONE_LINKED` + фабрика `phoneLinked(String phone)`
(payload `{ phone }`). Ключ шины — отдельный namespace `phone:…`, с хэшами токенов
не пересекается (хэши — base64url без `:`).

## 7. Браузер → Mini App через существующую сессию (D2, D3)

Сценарий: пользователь в браузере без Telegram (гостевая корзина и т.п.).

1. Браузер: `POST /session` (существующий). `CreateSessionResponse` получает новое
   nullable-поле `miniAppLink` = `https://t.me/<botUsername>/<app-name>?startapp=<rawToken>`
   (только если `enabled` и задан `app-name`). `hostRef` — как сейчас, через `hostRef(request)`.
   Raw-токен — Base64URL (43 символа) — укладывается в алфавит `startapp` `[A-Za-z0-9_-]` и лимит 512.
2. Браузер показывает ссылку/QR и опрашивает `/session/{token}/poll` (существующий).
3. Mini App открывается, `initData.start_param` = токен. Фронт вызывает
   `POST /miniapp/session` (вход самого пользователя Mini App) и, увидев `startParam`,
   показывает экран «Подтвердить вход в браузере?» с IP/UA сессии.
4. **`POST /miniapp/claim { token }`** (`tma`, `login-ttl`):
   - сессия не найдена / не PENDING / истекла / другой `botUserId` → `410`;
   - `requireContact=true` и нет телефона → `409 { status: "PHONE_REQUIRED" }`;
   - `codeConfirmation` выключен → `approve(tokenHash, user)` → `200 { status: "APPROVED" }`.
     `approveHandler` получает `ctx{ip/ua/hostRef сессии, channel=MINI_APP_CLAIM}`;
   - `codeConfirmation` включён → `awaitCode(tokenHash)` (браузер в poll получает
     `202 confirmCode`) → `200 { status: "AWAITING_CODE", choices: [int…], ip, userAgent }`.
     `choices` — тот же набор, что кнопки в боте (настоящий код + приманки по
     `codeButtons`), перемешанный. Для `TYPED` — `choices: []`, ввод вручную.
5. **`POST /miniapp/claim/confirm { token, code }`**:
   - верный код → `approve` → `200 { status: "APPROVED" }`;
   - неверный → попытка сгорает; после `maxCodeAttempts` → `reject(tokenHash)` →
     `403 { status: "REJECTED" }`, иначе `422 { attemptsLeft }`.
   - Счётчик попыток — в памяти по `tokenHash` (как `pendingLogins` в `DefaultAuthFlow`),
     с TTL = TTL сессии. Cooldown после серии отказов — переиспользуем логику
     `codeCooldown*` (если она отделима от `DefaultAuthFlow`; иначе выносим в общий
     helper — решается в плане).
6. Браузер получает `APPROVED` + payload через poll → приложение переносит корзину,
   чистит гостевые cookie (сторона приложения).

Повтор `claim`/`confirm` после approve → `410` (сессия одноразовая, D10).

Логику генерации `choices` и проверки кода выносим из `DefaultAuthFlow` в общий
`ConfirmCodeChallenge` (codeFor + decoys + check), чтобы бот и Mini App не расходились.

## 8. Безопасность и надёжность (D7–D12)

| # | Что | Решение |
|---|---|---|
| D7 | `initData` не обновляется, пока Mini App открыт | `login-ttl` (1h) — вход и claim; `request-ttl` (24h) — `me`, `phone`, `wait` |
| D8 | В white-label токен бота нужен до проверки подписи | `botId` в теле `session` или заголовке `X-Telegram-Bot-Id`; без него — модуль контроллера |
| D9 | `wait` держит соединение | ≤ `phone-wait-max-concurrent` (3) на `botUserId:telegramId`, сверх — 429 |
| D10 | Повторное подтверждение | Сессия одноразовая: approve под row-lock, повтор → 410. `/miniapp/session` не меняет состояние, кроме upsert пользователя |
| D11 | `tma`-заголовок = пропуск на `request-ttl` | Библиотека никогда не логирует `initData`/заголовок/подписанный контакт (только `telegramId` и `reason`). README: предупреждение про access-логи хоста |
| D12 | Исключение в `approveHandler` | Ловим в контроллере Mini App: транзакция откатывается, ответ `502 { error: "approve_failed" }` без деталей, лог error. Бот-flow не меняется |

## 9. Изменения публичного API (всё — обратно совместимо)

- `AuthContext`: новое поле `AuthChannel channel` (`BOT`, `MINI_APP`, `MINI_APP_CLAIM`) +
  `getChannel()`. Старый конструктор `(ip, ua, hostRef)` остаётся → `BOT`.
- `AbstractSessionService.approve(tokenHash, user, AuthChannel)` — перегрузка; старая
  `approve(tokenHash, user)` → `BOT`.
- `AuthEvent.Type.PHONE_LINKED` + `AuthEvent.phoneLinked(phone)`.
  ⚠ Хосты со `switch` по `AuthEvent.Type` без `default` получат предупреждение компилятора — отметить в CHANGELOG.
- `CreateSessionResponse.miniAppLink` (nullable).
- Новые классы в `…telegramauth.miniapp`: `MiniAppInitDataValidator`, `MiniAppInitData`,
  `MiniAppInitDataException`, `AbstractMiniAppAuthController`, `StandaloneContactHandler`,
  `MiniAppLinks`, `TelegramMiniAppProperties`, `MiniAppBotResolver`; общий `ConfirmCodeChallenge`.
- `MiniAppLinks.startAppLink(botUsername, appName, ref)` — алфавит `[A-Za-z0-9_-]`,
  длина 1..512, иначе `IllegalArgumentException`.

## 10. Конфигурация `telegram.mini-app.*`

| Свойство | По умолчанию | Назначение |
|---|---|---|
| `enabled` | `false` | Включает слой |
| `app-name` | — | Short name Mini App из BotFather; без него `miniAppLink` = null |
| `login-ttl` | `1h` | Макс. возраст `initData` для `session` / `claim` |
| `request-ttl` | `24h` | Макс. возраст `initData` для `me` / `phone` / `wait` |
| `create-user-on-contact` | `false` | Создавать пользователя из контакта без предыдущего входа |
| `phone-wait-max-timeout` | `30s` | Верхняя граница `?timeout` |
| `phone-wait-max-concurrent` | `3` | Одновременных `wait` на пользователя |

Текст подтверждения в чат — через `FlowMessages` (ключ `CONTACT_SAVED`, uz/ru/en),
переопределяется как остальные тексты flow.

## 11. Остаётся в приложении

- Гостевые сессии, корзина, перенос корзины в `approveHandler` по `hostRef`, очистка cookie.
- UI Mini App: экран «отправьте контакт», экран подтверждения claim, кнопки с цифрами.
- `requestContact()` — только по жесту пользователя (Telegram блокирует попапы без жеста);
  при `false` — повтор с пояснением; fallback через чат, если `isVersionAtLeast('6.9')` ложь.
- Проверка наличия телефона на сервере в эндпоинтах заказа.

## 12. Явно не делаем

OTP по SMS / Telegram Gateway; персональный `setChatMenuButton`; вебхуки
(`telegram.transport=polling|webhook` — отдельный релиз); распределённое ожидание
`PHONE_LINKED` между инстансами.

## 13. Тесты

- `MiniAppInitDataValidator`: фикстура с известным хэшем; подмена поля, чужой токен,
  истёкший `auth_date`, `auth_date` из будущего, пустая строка, нет `hash`;
  `signature` участвует в `data_check_string`.
- Подписанный контакт: валидный; чужой `user_id` → 403; битая подпись → 401.
- `StandaloneContactHandler`: контакт без pending-логина пишет `phone` и публикует
  `PHONE_LINKED`; чужой `contact.user_id` и групповой чат отбрасываются; неизвестный
  пользователь при `create-user-on-contact=false` игнорируется; BLOCKED не трогается.
- При pending-логине контакт по-прежнему идёт в login-flow; при `requireContact=false`
  handler сам занимает слот.
- Гонка: `wait` до контакта, контакт через 2с → `hasPhone: true`; без контакта — `false`
  по таймауту; 4-й одновременный `wait` → 429.
- `/miniapp/session`: новый пользователь; BLOCKED → 403; `requireContact` без телефона →
  `PHONE_REQUIRED` и хендлер не вызван; `channel=MINI_APP`; исключение хендлера → 502.
- `claim`: без кода → APPROVED + poll браузера получает payload; с кодом → AWAITING_CODE,
  poll → 202; верный код → APPROVED; неверные до лимита → REJECTED; повтор → 410;
  `channel=MINI_APP_CLAIM`, `hostRef` сессии доходит до хендлера.
- White-label: `botId` tenant'а → токен tenant'а; поддельный `botId` → 401.
- `MiniAppLinks`: алфавит, длина.

## 14. Документация и релиз

- README: раздел «Mini App» — включение, пример контроллера-наследника, две
  последовательности (`initData → session → requestContact → phone|wait` и
  `browser POST /session → miniAppLink → claim → confirm → poll`), таблица
  `telegram.mini-app.*`, предупреждение про логи; «Upgrading to 0.6.0».
- CHANGELOG `[0.6.0]` (Keep-a-Changelog), бамп `pom.xml` → `0.6.0`.
