# 1.1. UML Activity Diagram: `POST /api/v1/matches/submit`

## Експортована діаграма

![UML Activity Diagram for POST /api/v1/matches/submit](./01-matches-submit.png)

## Опис наскрізного потоку

Діаграма моделює процес подання результатів матчу з поділом відповідальності на 5 вертикальних доріжок (**Swim Lanes**):

1. **Frontend SPA (Client)** — ініціює запит за HAL-посиланням `_links.submit_match` і відображає фінальний результат (успіх або картку помилки).
2. **match-analytics-service** — оркестратор процесу: перевіряє JWT, валідує передумови ростеру, отримує розрахунок рейтингу, архівує ростер, зберігає матч у БД та виконує компенсаційний відкат (Saga) у разі збою.
3. **roster-service** — повертає поточний стан ростеру (`GET /api/v1/rosters/{id}`), переводить його в `ARCHIVED` (`POST /api/v1/rosters/{id}/archive`) або відкочує назад у `LOCKED` (`POST /api/v1/rosters/{id}/unarchive`).
4. **rank-calculator-service** — stateless-сервіс для обчислення `DeltaRR` та статусу рангу (`POST /internal/v1/calculate-rating`).
5. **analytics_db (PostgreSQL)** — транзакційне збереження результатів матчу.

## Код діаграми (PlantUML)

```plantuml
@startuml
title POST /api/v1/matches/submit — End-to-End Activity Diagram (Swim Lanes)

skinparam ActivityBackgroundColor #FFFFFF
skinparam ActivityBorderColor #334155
skinparam ActivityDiamondBackgroundColor #FEFCE8
skinparam ActivityDiamondBorderColor #CA8A04
skinparam ArrowColor #334155
skinparam SwimlaneTitleFontStyle bold
skinparam SwimlaneBorderThickness 1.5

|#EEF2FF|Frontend SPA (Client)|
|#F0FDF4|match-analytics-service|
|#FFF7ED|roster-service|
|#FDF4FF|rank-calculator-service|
|#F1F5F9|analytics_db (PostgreSQL)|

|Frontend SPA (Client)|
start
:User submits Match Form;
:Follow HAL _links.submit_match\n**POST /api/v1/matches/submit**\nHeader: Authorization: Bearer <token>;

|match-analytics-service|
:Receive **POST /api/v1/matches/submit**\n@ExecuteOn(TaskExecutors.BLOCKING);

if (JWT header present, startsWith "Bearer "\nand valid signature / role?) then ([missing / invalid / forbidden])
  :Throw HttpStatusException\n(**401 UNAUTHORIZED** / **403 FORBIDDEN**);
  |Frontend SPA (Client)|
  :Render Red Error Card\n**401 Unauthorized / 403 Forbidden**;
  stop
else ([valid JWT])
  |match-analytics-service|
  :Request roster status via\nRosterServiceClient.getRoster(rosterId, token)\n**GET /api/v1/rosters/{id}**;
endif

|roster-service|
:Handle **GET /api/v1/rosters/{id}**\nReturn RosterResponseDto (status);

|match-analytics-service|
if (Roster status == ARCHIVED?) then ([yes: status == ARCHIVED])
  :Throw HttpStatusException\n(**409 CONFLICT**);
  |Frontend SPA (Client)|
  :Render Amber Error Card\n**409 Conflict** (Roster already archived);
  stop
elseif (Roster status == LOCKED?) then ([no: DRAFT / 404 / Client Exception])
  :Throw HttpStatusException\n(**400 BAD_REQUEST**);
  |Frontend SPA (Client)|
  :Render Red Error Card\n**400 Bad Request** (Roster must be LOCKED);
  stop
else ([yes: status == LOCKED])
  |match-analytics-service|
  :Call RankCalculatorClient.calculateRating()\n**POST /internal/v1/calculate-rating**;
endif

|rank-calculator-service|
:Handle **POST /internal/v1/calculate-rating**\nCalculate DeltaRR (ACS, K/D, round margin)\n(Stateless Pure FP);
:Return RatingResultDto (deltaRr, tierStatus);

|match-analytics-service|
:Archive roster via\nRosterServiceClient.archiveRoster(rosterId, token)\n**POST /api/v1/rosters/{id}/archive**;

|roster-service|
:Handle **POST /api/v1/rosters/{id}/archive**\nTransition LOCKED -> ARCHIVED;

|match-analytics-service|
if (Archive response == 409 Conflict?) then ([yes: race condition])
  :Throw HttpStatusException\n(**409 CONFLICT**);
  |Frontend SPA (Client)|
  :Render Amber Error Card\n**409 Conflict** (Concurrent submit);
  stop
elseif (Archive succeeded (200 / 204)?) then ([no: 4xx / error])
  :Throw HttpStatusException\n(**400 BAD_REQUEST**);
  |Frontend SPA (Client)|
  :Render Red Error Card\n**400 Bad Request** (Archive failed);
  stop
else ([yes: 200 OK / 204 No Content])
  |match-analytics-service|
  :Begin DB Transaction\nPersist MatchResult & PlayerStats;
endif

|analytics_db (PostgreSQL)|
:INSERT INTO matches (...)\nCOMMIT transaction;

|match-analytics-service|
if (DB commit succeeded?) then ([no: SQL / DB Exception])
  :Trigger Saga Compensation\nRosterServiceClient.unarchiveRoster(rosterId, token)\n**POST /api/v1/rosters/{id}/unarchive**;
  |roster-service|
  :Handle **POST /api/v1/rosters/{id}/unarchive**\nRollback status ARCHIVED -> LOCKED;
  |match-analytics-service|
  :Throw HttpStatusException\n(**500 INTERNAL_SERVER_ERROR**);
  |Frontend SPA (Client)|
  :Render Red Error Card\n**500 Internal Server Error**\n(DB failed, roster rolled back to LOCKED);
  stop
else ([yes: commit OK])
  |match-analytics-service|
  :Return **200 OK**\nMatchCalculationResponseDto (deltaRr, tierStatus);
endif

|Frontend SPA (Client)|
:Render Green Result Card\n(+DeltaRR, Tier Status);
:Refresh roster state\n**GET /api/v1/rosters/{id}**;

|roster-service|
:Handle **GET /api/v1/rosters/{id}**\nReturn updated Roster (ARCHIVED);

|Frontend SPA (Client)|
:Update UI to ARCHIVED PHASE;
stop
@enduml
```