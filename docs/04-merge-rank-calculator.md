# ADR-004: Об'єднання `rank-calculator-service` із `match-analytics-service`

## Статус
**Proposed** (2026-12)  
*Уточнює межі контейнерів з ADR-002 (GCP Cloud Run + Neon PostgreSQL): кількість бекенд-сервісів зменшується з трьох до двох.*

---

## Контекст

### Архітектурна картина VTH (як ми побачили межі системи)
Під час проєктування та розгортання **Valorant Tactical Hub** система була побудована на трьох принципах:
1. **Pragmatic DDD (Bounded Contexts):** `roster-service` (Core Domain: агрегат `Roster`, стани `DRAFT → LOCKED → ARCHIVED`, інваріанти 5 агентів і ролі `CAPTAIN`, JWT + HAL `_links`), `match-analytics-service` (оркестрація подання матчу та історія) і `rank-calculator-service` (stateless-розрахунок `DeltaRR` за `ACS`, `K/D`, різницею раундів).
2. **Hexagonal (Clean) Architecture:** бізнес-ядро кожного сервісу ізольоване від HTTP, PostgreSQL і Micronaut через порти та адаптери (`RosterServiceClient`, `RankCalculatorClient`, JDBC-репозиторії).
3. **Database per Service:** ізольовані `roster_db` та `analytics_db` у Neon PostgreSQL без чужих JOIN; `rank-calculator-service` не має власної БД (Pure FP).

### Проблема, виявлена після деплою в хмару та моделювання `POST /api/v1/matches/submit`
На діаграмі діяльності (`docs/01-matches-submit.md`) та після реального розгортання в **Google Cloud Run** (`europe-west3`, `min-instances=0`) і **Neon** (`eu-central-1`, авто-сон за ~5 хв) проявилися витрати, непомітні локально:

```text
SPA → match-analytics-service
        ├─► GET  /api/v1/rosters/{id}              (перевірка LOCKED)
        ├─► POST /internal/v1/calculate-rating     (rank-calculator-service)
        ├─► POST /api/v1/rosters/{id}/archive      (архівація)
        └─► INSERT INTO analytics_db               (збій → компенсація POST /api/v1/rosters/{id}/unarchive)
```

* **Каскадний холодний старт (Cold Start):** перший запит після 10–15 хв простою будить `match-analytics-service`, той синхронно будить `rank-calculator-service` і `roster-service`, паралельно прокидається Neon. Замість мікросекундного обчислення в пам'яті система додає зайву ланку очікування (2–5 с) і ризик перевищення тайм-ауту клієнта.
* **Nano-service trap:** `rank-calculator-service` — це детермінована чиста функція без стану, без БД і лише з одним споживачем (`match-analytics-service`). Ціна окремого контейнера (JSON-серіалізація, TLS, `@Retryable`, Circuit Breaker, окремий Jib-образ і `RANK_CALCULATOR_URL`) непропорційна користі від мережевої ізоляції.
* **Зайва точка відмови в CP-сценарії:** `submit_match` працює за пріоритетом Consistency (CP) — якщо `rank-calculator-service` недоступний після ретраїв, запис матчу відхиляється. Доступність ключової операції залежить від мережевого виклику простої арифметики.

**Мета:** прибрати зайвий синхронний HTTP-стрибок і третій контейнер із критичного шляху `POST /api/v1/matches/submit`, зберігши гексагональну ізоляцію логіки рейтингу в коді для майбутньої еволюції.

---

## Рішення

Об'єднати **`rank-calculator-service`** із **`match-analytics-service`**, перетворивши розрахунок `DeltaRR` на ізольований **in-process доменний модуль** усередині `match-analytics-service`.

```text
БУЛО (3 бекенд-контейнери):              СТАЛО (2 бекенд-контейнери):

roster-service ──┐                       roster-service ──┐
match-analytics ─┼─► rank-calculator     match-analytics ─┘
                 │   (HTTP, Cloud Run)     └─ analytics.rating (in-process port)
roster_db / analytics_db                 roster_db / analytics_db
```

### 1. Збереження меж у коді (Hexagonal Architecture)
Ми зливаємо **одиницю розгортання**, а не **доменну модель**:
* Логіка розрахунку переноситься в окремий пакет `ua.cdu.edu.fotius.fspm.valorant.analytics.rating` (`RatingInput`, `DeltaRR`, `RatingFormula`) без імпортів із шарів `http`, `persistence` або `roster`.
* Оркестратор `match-analytics-service` залежить від внутрішнього порту:
  ```java
  public interface RatingCalculatorPort {
      DeltaRR calculate(RatingInput input);
  }
  ```
* HTTP-адаптер `RankCalculatorClient` (разом із його timeout/retry-конфігурацією) замінюється на in-process адаптер `LocalRatingCalculator` через Micronaut compile-time DI.
* Межа пакету фіксується в CI (наприклад, через ArchUnit), щоб уникнути ерозії архітектури.

### 2. Контракти та зберігання даних
* **Публічні контракти (Zero Breaking Changes):** `POST /api/v1/matches/submit`, `/api/v1/rosters/*`, HAL `_links` та Frontend SPA не змінюються.
* **Внутрішній контракт:** `POST /internal/v1/calculate-rating` позначається як `deprecated` у `open-api/openapi.yaml` і видаляється після переходу.
* **Бази даних:** `analytics_db` залишається у виключному володінні `match-analytics-service`; нових таблиць чи Flyway-міграцій не потрібно.

### 3. План міграції (Expand & Contract)
1. Додати порт `RatingCalculatorPort`, пакет `analytics.rating` і `LocalRatingCalculator` у `match-analytics-service` (з перемикачем `rating.mode=local|remote`).
2. Задеплоїти `match-analytics-service` у режимі `local` та перевірити E2E-сценарій (`DRAFT → LOCKED → Submit → DeltaRR`).
3. Видалити `rank-calculator-service` із Cloud Run, прибрати `RANK_CALCULATOR_URL` зі змінних оточення, очистити `settings.gradle`, `Makefile` та образ у `cnu-repo`.
4. Деплой спрощується: порядок фаз зберігається через зв'язок `roster ↔ match-analytics` (Фаза 1: `roster` → Фаза 2: `match-analytics` → Фаза 3: wiring + frontend), але з Фази 1 зникає деплой третього сервісу.

---

## Архітектурний аналіз

### 1. DDD Bounded Contexts та темп змін (Volatility)
* **Єдина мова:** `Roster` і `Match Analytics` — різні Bounded Contexts, тому їхня межа залишається незмінною. Натомість `Rank Calculator` оперує тими самими термінами результату матчу (`ACS`, `K/D`, `Round Margin`, `DeltaRR`) і не має власного агрегату чи життєвого циклу — це політика обчислення в межах контексту матчу.
* **Контраргумент про Volatility (чесно):** у продуктивному середовищі баланс-патчі формули `DeltaRR` можуть виходити частіше, ніж змінюється схема історії матчів. Проте зараз обидва компоненти підтримує одна команда в одному релізному циклі. Ізоляція змін забезпечується на рівні модуля (`RatingCalculatorPort`), а винесення в окремий сервіс відкладається за принципом **YAGNI** до появи реальної автономної команди або незалежного релізного циклу.

### 2. Модель масштабованості Scale Cube (осі X, Y, Z)
* **Вісь X (Клонування):** навантаження 1:1 — кожен `submit_match` викликає рівно один розрахунок `DeltaRR` (мікросекунди CPU). Реальним вузьким місцем є мережа та JDBC, тому горизонтальне авто-масштабування об'єднаного `match-analytics-service` у Cloud Run повністю покриває поточний профіль навантаження.
* **Вісь Y (Функціональний поділ):** свідомо прибираємо надлишковий поділ там, де немає незалежного навантаження, зберігаючи ключову межу `roster-service ↔ match-analytics-service` (ізоляція драфту від аналітики — Bulkhead).
* **Вісь Z (Партиціювання даних):** не зачіпається, оскільки калькулятор stateless; майбутнє партиціювання `analytics_db` за регіоном (`EU/NA/APAC`) або Neon Read Replicas залишається незмінним.

### 3. Мережеві витрати, відмовостійкість та Cold Start

| Метрика (`POST /api/v1/matches/submit`) | Було (3 сервіси) | Стане (2 сервіси) |
|---|---|---|
| Синхронні міжсервісні HTTP-виклики | 3 (`GET roster`, `POST rank`, `POST archive`) | **2** (`GET roster`, `POST archive`) |
| Контейнери Cloud Run у критичному шляху | 3 (`match`, `roster`, `rank`) | **2** (`match`, `roster`) |
| Час обчислення `DeltaRR` | RTT + JSON + можливий Cold Start (2–5 с) | **< 1 мс (виклик у JVM)** |
| Retry / Timeout / Circuit Breaker для `rank` | Потрібні | **Не потрібні** |
| Точка відмови «`rank` повернув 503 / timeout» | Є (зриває CP-запис) | **Усунута** |

*Компенсація (Saga `unarchive`) та ідемпотентність (`Idempotency-Key` / перевірка `ARCHIVED → 409`) продовжують працювати без змін.*

### 4. Когнітивне навантаження та операційна складність
* Кількість Gradle-модулів, Jib-образів у Artifact Registry (`cnu-repo`) та сервісів у Cloud Run зменшується з **3 до 2**.
* Зникає одна змінна оточення (`RANK_CALCULATOR_URL`), один внутрішній OpenAPI-контракт і один HTTP-клієнт із налаштуваннями resilience.
* Спрощується налагодження (повний цикл розрахунку в одному процесі й одному потоці логів) та інтеграційне тестування (менше HTTP-моків, швидші збірки `make build-docker`).

---

## Наслідки (Trade-offs)

### Переваги (+)
* **(+) Коротший Cold Start і менша затримка:** мінус 1 синхронний HTTP-виклик і мінус 1 контейнер у ланцюжку пробудження Cloud Run.
* **(+) Вища надійність запису:** усунуто цілий клас мережевих збоїв у CP-операції `submit_match`.
* **(+) Простіша інфраструктура та DevOps:** швидша збірка 2 образів замість 3, менше витрат vCPU/RAM на холодні старти та менше конфігурацій деплою.
* **(+) Збережена чистота архітектури:** завдяки `RatingCalculatorPort` і пакетній ізоляції формула залишається покритою швидкими unit-тестами без БД.

### Компроміси та свідомо прийняті мінуси (−)
* **(−) Втрата незалежного масштабування (вісь X) для рейтингу:** якщо обчислення стануть важкими, доведеться масштабувати весь `match-analytics-service` разом із пулом з'єднань до `analytics_db`.
* **(−) Спільний релізний цикл:** будь-який баланс-патч формули `DeltaRR` вимагає передеплою `match-analytics-service`.
* **(−) Єдиний технологічний стек:** доки логіка в JVM, неможливо переписати калькулятор на іншу мову (наприклад, Python для ML) без зворотного виділення.
* **(−) Ризик ерозії меж у коді:** без мережевого бар'єра розробники можуть порушити інкапсуляцію пакета `rating` (мітигація: ArchUnit-перевірка в CI та code review).
