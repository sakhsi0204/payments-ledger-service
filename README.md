# Payments Ledger Service

A **payments backend that moves money between accounts using double-entry bookkeeping**. It is built to prove that it never loses, duplicates or invents money, even under concurrent load, client retries and crashes.

It is one Java / Spring Boot application with a PostgreSQL database. Every money movement is written as balanced ledger entries, and its event is saved in the same database transaction, then published to Kafka.

Correctness is **tested, not assumed**: the project includes a 1,000,000-transfer stress test, a crash-recovery test, a reconciliation job that checks the books, and a benchmark of two locking strategies.

> **Status: in progress.** Accounts, deposits, transfers, holds, reversals and statements work, with a choice of row or optimistic locking, and every movement is announced in Kafka through an outbox and turned into one notification. The books are checked every night. Everything can be tried in Swagger UI. Every request needs an API key, and clients can use only their own accounts. Repeating a request with the same key is safe. Each key can make a limited number of requests per minute. A Grafana dashboard shows how the ledger is doing. This README describes the finished project and doubles as the guide for building it. Progress is tracked in the [Build log](#build-log); the results tables hold measured numbers.

---

## Features

- **Accounts:** create, view, freeze, unfreeze and close (only when the balance is zero).
- **Deposits:** an admin adds money to an account from a system account called *External funding*.
- **Transfers:** move money between two accounts atomically; refused if the available balance is too low.
- **Holds:** reserve money now and charge it later. Reserved money can't be spent elsewhere.
- **Capture, release and expiry:** charge all or part of a hold (the rest is released), cancel it, or let a scheduled job release it after 7 days.
- **Reversals:** undo a transfer by posting the opposite entries, linked to the original. Nothing is ever deleted.
- **Statements:** an account's entries, paginated, with a running balance and date filters.
- **Idempotent requests:** every request that moves money needs an `Idempotency-Key`; a repeat returns the stored response instead of moving money again.
- **Events:** every money movement publishes an event through a transactional outbox to Kafka. A notifications consumer records one notification per event and skips duplicates.
- **Reconciliation:** a nightly and on-demand check that the books balance, with a stored report.
- **Two locking strategies:** row locking or optimistic locking, chosen by one setting so both can be benchmarked.
- **Security:** hashed API keys, client and admin roles, and a rate limit per key.
- **Monitoring:** Prometheus metrics, a Grafana dashboard and structured JSON logs.
- **[Live demo](https://payments-ledger-q2kd.onrender.com):** send pretend money and follow it through the ledger, watch live charts, and try every endpoint. The demo key is already filled in. The first visit can take a minute or more, because the free server sleeps when nobody uses it.

**Out of scope:** real money, UPI or bank integration; KYC, sign-up and passwords; multiple currencies; a full web frontend (one page shows the book and documents the API); microservices; a mobile app.

---

## Architecture

```mermaid
flowchart LR
    C["API client<br/>front page, k6"] -->|"HTTPS + API key"| API["Spring Boot API<br/>auth, rate limit, idempotency"]
    API --> L["Ledger service<br/>locks accounts in ID order"]
    L -->|"entries + outbox event<br/>in one transaction"| DB[("PostgreSQL")]
    DB -->|"unsent events"| P["Outbox publisher"]
    P --> K["Kafka<br/>ledger.events"]
    P -->|"after 10 failures"| DLT["Dead-letter topic"]
    K --> N["Notifications consumer<br/>skips duplicates"]
    R["Reconciliation job<br/>nightly 02:00 IST + on demand"] --> DB
    M["Prometheus + Grafana"] -->|"scrapes metrics"| API
```

**Flow of a transfer:**
1. **Check the request:** authenticate the API key, apply the rate limit, validate the body, and look up the `Idempotency-Key`. If the key was already used for the same request, return the stored response.
2. **Move the money:** in one database transaction, lock both accounts in ascending ID order, check status and available balance, write one debit and one credit entry, update the cached balances, and save the outbox event and the idempotent response.
3. **Publish the event:** a background worker picks up unsent outbox rows, sends them to Kafka and marks them published. If the app crashes in between, the event is sent after restart.
4. **Check the books:** reconciliation recomputes balances from the entries and reports any mismatch. It never changes a balance.

The free live server has no Kafka, so a setting switches to an in-process publisher that reads the same outbox.

---

## Tech Stack

| Layer | Tools |
|---|---|
| Language | Java 25 (LTS) |
| Framework | Spring Boot 4.2, Spring MVC |
| Build | Maven, through the included wrapper (`./mvnw`) |
| Database | PostgreSQL 18, Spring Data JPA (Hibernate 7), Flyway 12 migrations |
| Events | Apache Kafka 4.4 (no ZooKeeper), Spring for Apache Kafka, transactional outbox |
| Security | Spring Security 7 (API keys), Bucket4j 8 (rate limiting), Bean Validation |
| API docs | springdoc-openapi 3, shown by the app's own page (plain HTML, CSS and JavaScript, no build step) |
| Monitoring | Micrometer, Prometheus 3, Grafana 13 |
| Testing | JUnit 6, AssertJ, MockMvc, Testcontainers 2, JaCoCo |
| Load testing | k6 2 |
| Local environment | Docker Compose, on Colima (macOS) |
| CI | GitHub Actions, secret scanning |
| Live demo | Render (app) + Neon (PostgreSQL), both on free plans |

**Why these versions:**
- **Java 25** is the newest long-term-support release. Java 27 is newer but short-lived.
- **Spring Boot 4.2** gets free updates until December 2027. Free support for 3.5, the last 3.x version, ended in June 2026.
- **PostgreSQL 18** is supported until 2030 and is Neon's default, so local and live match. Version 19 is only a month old.
- **Random-sequence tests use plain JUnit** with logged seeds, so a failed run can be repeated. jqwik, the usual library, is in maintenance mode and targets JUnit 5, while Spring Boot 4.2 uses JUnit 6.
- **Colima** runs Docker containers without Docker Desktop and uses less memory.

Java library versions live in [pom.xml](pom.xml); most are set by Spring Boot, so they are tested together. Command-line tools are in [requirements.txt](requirements.txt).

---

## Project Structure

Planned layout; adjust it here if the code ends up different.

```
project2/
├── src/main/java/com/sakshigautam/ledger/
│   ├── account/          # accounts: create, freeze, close; both locking strategies
│   ├── statement/        # paginated statements with running balances
│   ├── transfer/         # deposits, transfers, reversals
│   ├── hold/             # holds, capture, release, expiry job
│   ├── posting/          # ledger core: the only code that moves money
│   ├── idempotency/      # stored responses for repeated requests
│   ├── outbox/           # outbox rows, publisher (Kafka or in-process)
│   ├── notification/     # event consumer, duplicate skipping
│   ├── reconciliation/   # balance checks and stored reports
│   ├── security/         # API keys, roles, rate limiting
│   ├── common/           # error format, configuration, request IDs
│   ├── monitoring/       # the live numbers behind the front page's charts
│   └── demo/             # sample data for the live demo
├── src/main/resources/
│   ├── application.yml   # plus one file per profile: local, demo (test is in src/test)
│   ├── static/           # the front page: live book, monitoring and API reference
│   └── db/migration/     # Flyway SQL migrations
├── src/test/java/        # unit, integration, contract, random-sequence, stress tests
├── load-tests/           # k6 scripts
├── monitoring/           # Prometheus settings, Grafana dashboard (JSON)
├── docs/adr/             # decision records
├── .github/workflows/    # CI, plus a manual stress/load workflow
├── docker-compose.yml    # PostgreSQL, Kafka, Prometheus, Grafana
├── Dockerfile            # the app, for the live demo
├── docker/               # used while the image is built: download settings, start-up cache
├── render.yaml           # settings of the live demo on Render
├── pom.xml               # Java dependencies and build
├── mvnw, .mvn/           # Maven wrapper, no Maven install needed
├── requirements.txt      # command-line tools to install (Homebrew)
├── .gitleaks.toml        # secret scan settings
├── .env.example
├── LICENSE
└── README.md
```

---

## Data Model

All amounts are whole **paise** stored as `bigint` (₹1 = 100 paise). No floating-point type is used anywhere.

| Table | Key fields | Purpose |
|---|---|---|
| `accounts` | id (UUID), owner_client_id, name, kind (`CUSTOMER`, `SYSTEM`), status (`ACTIVE`, `FROZEN`, `CLOSED`), balance_paise, held_paise, version, created_at | One row per account; the balance is a cached total of its entries |
| `transactions` | id, type (`DEPOSIT`, `TRANSFER`, `HOLD`, `CAPTURE`, `RELEASE`, `REVERSAL`), reference, reverses_id, hold_id, created_at | One row per money movement. `HOLD` and `RELEASE` only change the held amount, so they have no entries |
| `entries` | id, transaction_id, account_id, amount_paise (negative = debit), balance_after_paise, created_at | The double-entry lines; each transaction's lines sum to zero. `balance_after_paise` is the account's balance right after the entry |
| `holds` | id, account_id, destination_account_id, amount_paise, captured_paise, status (`ACTIVE`, `CAPTURED`, `RELEASED`, `EXPIRED`), expires_at, created_at | Money reserved but not yet moved, and the account that receives it on capture |
| `idempotency_keys` | client_id + key (unique), request_hash, response_status, response_body, expires_at | Stored results, so a retry gets the same answer; `response_body` is text, so a repeat is identical byte for byte |
| `outbox_events` | id, transaction_id (unique), event_type, aggregate_id (the account used as the Kafka key), payload (jsonb), created_at, published_at, attempts, next_attempt_at, dead_lettered_at | Events saved with the money movement, and how far sending them has got |
| `processed_events` | event_id, consumer, processed_at | Lets a consumer skip events it has handled |
| `notifications` | id, event_id (unique), account_id, message, created_at | One notification per event, written by the consumer |
| `api_clients` | id, name, key_hash, role (`CLIENT`, `ADMIN`), rate_limit | API keys, stored only as hashes |
| `reconciliation_runs` | id, started_at, finished_at, accounts_checked, mismatches, details (jsonb) | History of every reconciliation |

The core tables (`api_clients`, `accounts`, `transactions`, `entries`, `outbox_events`) exist now. Each remaining table is added by a new Flyway migration in the build step that needs it. A migration that has been pushed is never edited; changes go in a new one.

**The database enforces the key rules itself**, so a bug in the app can't quietly break them:
- a customer's available balance can't go below zero, and an account holding money can't be closed
- `entries` and `transactions` rows can't be updated or deleted
- a transaction can be reversed only once, and has at most one outbox event
- a hold ends only once: captured or released, never both
- API keys can be stored only as SHA-256 hashes

*External funding* is the only account allowed to go negative. It stands for money entering from outside, so the sum of all balances is always zero.

---

## Rules That Must Always Hold

Check every change against this section.

### Invariants

Each one needs an automated test that proves it.

1. The entries of every transaction sum to zero.
2. The entries of all accounts together sum to zero.
3. Each account's cached balance equals the sum of its entries.
4. A customer account's available balance (balance minus active holds) never goes below zero.
5. Entries are never updated or deleted; mistakes are fixed with a reversal.
6. The same `Idempotency-Key` from the same client moves money at most once and always returns the same response (keys are kept for 24 hours).
7. Every committed money movement has exactly one outbox event, written in the same database transaction.

### Business rules

- Amounts are positive whole paise. One transfer, deposit or hold is at most ₹10,00,000 (configurable).
- An account can't transfer to itself. Frozen or closed accounts can't send or receive.
- A hold names its destination account when it is created; a capture pays that account.
- A hold can be captured only while active, for at most its amount and only once. A partial capture releases the rest.
- Only the owner of the held account can create, capture or release a hold.
- Holds expire after 7 days by default. A job releases them within a minute, and an expired hold can't be captured even before the job reaches it.
- A frozen account can't create or capture holds, but its holds can still be released, because no money leaves it.
- A transfer can be reversed once, and only if the receiving account still has the money available. Both accounts must be active, so a frozen account has to be unfrozen first. Only admins can reverse, and only transfers: not deposits, captures or other reversals.
- Scheduled jobs that were missed while the app was down or asleep run at the next startup.

### Idempotency

- The key, the money movement and the stored response are saved in one database transaction, so a crash can't separate them.
- Copies that arrive together wait for the first one, then get its response. A repeat has the header `Idempotent-Replayed: true`.
- Refusals such as `INSUFFICIENT_FUNDS` are stored too: to try again after adding money, send a new key. Requests stopped earlier (invalid fields, no access to the endpoint) and unexpected errors are not stored, so the same key can be used again.
- Formatting and field order don't matter, but a different value or endpoint returns `IDEMPOTENCY_KEY_REUSED`. Each client has its own keys.
- An hourly job deletes expired keys.

### Concurrency

- Accounts are always locked in ascending ID order, so two opposite transfers can't deadlock.
- `LEDGER_LOCKING_STRATEGY` chooses the strategy at startup: `row` (the default) or `optimistic`.
- **Row locking** uses `SELECT … FOR UPDATE`: a second transfer on the same account waits for the first.
- **Optimistic locking** reads without locking, and saves an account only if its `version` is unchanged. On a conflict the whole database transaction is undone and run again, up to 3 times, after a random pause of at most 10, 20, then 40 ms. After that the API returns `CONCURRENT_UPDATE`. Nothing was saved, so the same request can be sent again with the same key.
- With either strategy, the accounts are loaded first, and hold and reversal state is read only after that. Any change to that state also changes an account, so a conflict can't go unnoticed.
- Every deposit changes the External funding account, so with optimistic locking, deposits made at the same moment conflict with each other.
- Transactions use PostgreSQL's default isolation level, `READ COMMITTED`: the row lock or the version check prevents lost updates. Both strategies are tested on one "hot" account that most transfers hit.

### Events

- **Types:** `TransferPosted`, `TransferReversed`, `DepositPosted`, `HoldCreated`, `HoldCaptured`, `HoldReleased`.
- **Payload:** event ID, type, transaction ID, account IDs, amount in paise, timestamp and schema version, plus the hold ID for holds and the reversed transaction's ID for reversals. The event ID is the outbox row's ID, added when the event is published.
- **Topics:** `ledger.events`, with 6 partitions, and `ledger.events.dlt` for dead letters. The app creates them the first time it reaches Kafka, so it also starts and moves money without Kafka.
- **Publishing:** each running app has one worker that looks for unsent events every 200 ms. It claims rows with `FOR UPDATE SKIP LOCKED`, so several apps can run side by side.
- **Ordering:** each event is keyed by the account the money leaves (for a deposit, the account that receives it). A worker takes a key only by locking its oldest unsent event, then sends that key's events one at a time, so they arrive in order. Different keys are sent at the same time. A transfer has one event, so order is not promised for the receiving account.
- **Failures:** a failed event is tried again after 1, 2, 4… seconds, up to a minute apart. Meanwhile later events with the same key wait, and other keys go on. After 10 failed attempts, about 4 minutes, it goes to the dead-letter topic with the reason in a header, an alert metric rises, and the key's next events follow. While Kafka is down the dead-letter topic can't be reached either, so no event is given up on: all of them are sent once Kafka is back.
- **Delivery is at least once:** an event is marked as sent only after Kafka confirms it. If the app dies in between, the event is sent again with the same `eventId`, and consumers skip it.
- **Notifications:** the consumer marks an event as handled in `processed_events` and saves its notification in one transaction, so an event that arrives twice still gives one notification. Money that moved is announced to the account that received it; a hold, to the account it is on.
- **Consumer problems:** an event that can never be handled, such as unreadable JSON or an unknown account, goes to the dead-letter topic at once. Anything else, such as a database that is down, is tried again until it works, at most 30 s apart.
- **Without Kafka:** `LEDGER_EVENT_PUBLISHER=in-process` hands the same events to listeners inside the app. A dead letter is then only marked in the outbox and logged.

### Reconciliation checks

1. Every transaction's entries sum to zero.
2. All entries together sum to zero.
3. Each cached balance equals the sum of that account's entries.
4. Each cached held amount equals the sum of that account's active holds.
5. No customer account has a negative available balance.
6. Every transaction has an outbox event.

- **When:** every night at 02:00 Indian time, and whenever an admin asks. The app asks every minute, and as soon as it starts, whether there has been a run since the last 02:00, so a missed or failed run is made up for.
- **While money moves:** all checks read one database snapshot (`REPEATABLE READ`), so transfers in progress are neither blocked nor mistaken for mismatches.
- **Report:** the number of mismatches, and for each check up to 100 examples with the ID and what is wrong. A mismatch is also logged as an error. Balances are never changed.

### Security

- API keys are stored only as SHA-256 hashes. The admin and demo client keys come from `ADMIN_API_KEY` and `DEMO_API_KEY` at startup; changing one and restarting replaces that key.
- Clients see and use only their own accounts. Both sides of a transfer can view it.
- Admins can view every customer account and transfer, but can't send money from an account they don't own.
- Each key can make 100 requests per minute by default. It can use them all at once, and then gets a new one every 0.6 s. Over the limit, the API returns 429 with `Retry-After` before doing any work, so the same `Idempotency-Key` can be used again.
- Every request body is validated and can have at most 64 KB. Unknown fields are rejected, and so are numbers sent as text.
- Secrets come only from environment variables. `.env` is never committed, and the admin key is never published.

---

## API

REST over JSON under `/api/v1`, with interactive docs on the front page (`/`), which builds itself from the OpenAPI description at `/v3/api-docs`; Swagger UI stays at `/swagger-ui`. Every API request needs an `X-API-Key` header; requests that move money also need an `Idempotency-Key`.

| Method | Path | Purpose | Role |
|---|---|---|---|
| POST | `/accounts` | Create an account | Client |
| GET | `/accounts/{id}` | Details, balance and available balance | Client (own), Admin |
| GET | `/accounts/{id}/statement?cursor=&limit=&from=&to=` | Entries with running balance, newest first | Client (own), Admin |
| POST | `/accounts/{id}/freeze`, `/unfreeze`, `/close` | Change account status | Admin |
| POST | `/deposits` | Add money from External funding | Admin |
| POST | `/transfers` | Move money between two accounts | Client |
| GET | `/transfers/{id}` | A transfer and its entries; its status is `POSTED` or `REVERSED` | Client (own), Admin |
| POST | `/transfers/{id}/reverse` | Reverse a transfer | Admin |
| POST | `/holds` | Reserve money | Client |
| POST | `/holds/{id}/capture` | Charge all or part of a hold | Client |
| POST | `/holds/{id}/release` | Cancel a hold | Client |
| POST | `/admin/reconciliation` | Run reconciliation now | Admin |
| GET | `/admin/reconciliation/latest` | Latest reconciliation report | Admin |

**Statement pages** hold 50 entries by default and at most 100 (`limit`). Pass the `nextCursor` of one page as the `cursor` of the next; it is `null` on the last page. `from` and `to` are dates such as `2027-01-31`, both included, in Indian time.

`/actuator/health` is public and `/actuator/prometheus` is restricted; both sit outside `/api/v1`.

**Errors** use the problem-details JSON format (RFC 9457), each with a stable `code`:

| HTTP | Code | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | Missing, unknown or invalid field, missing `Idempotency-Key`, amount not positive whole paise or over the limit, same account on both sides |
| 401 | `UNAUTHENTICATED` | Missing or unknown API key |
| 403 | `FORBIDDEN` | Account belongs to another client, or admin route |
| 404 | `NOT_FOUND` | Unknown account, transfer, hold or address |
| 405 | `METHOD_NOT_ALLOWED` | The address exists, but not for this HTTP method |
| 406 | `NOT_ACCEPTABLE` | The client asked for a format other than JSON |
| 409 | `IDEMPOTENCY_KEY_REUSED` | Same key sent with a different request body |
| 409 | `ALREADY_REVERSED` | Transfer was already reversed |
| 409 | `BALANCE_NOT_ZERO` | Closing an account that still has money |
| 409 | `CONCURRENT_UPDATE` | Only with optimistic locking: it ran out of retries; safe to send again with the same key |
| 413 | `REQUEST_TOO_LARGE` | The request body is over 64 KB |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | The request body isn't sent as JSON |
| 422 | `INSUFFICIENT_FUNDS` | Available balance too low |
| 422 | `ACCOUNT_NOT_ACTIVE` | Account is frozen or closed |
| 422 | `HOLD_NOT_ACTIVE` | Hold already captured, released or expired |
| 429 | `RATE_LIMITED` | Too many requests for this API key |
| 500 | `INTERNAL_ERROR` | A bug on our side; the details are only in the logs, under the response's `X-Request-Id` |

When fields are at fault, `errors` lists each one:

```json
{
  "title": "Bad Request",
  "status": 400,
  "detail": "Some fields are not valid",
  "code": "VALIDATION_FAILED",
  "errors": [{ "field": "amountPaise", "message": "must be greater than 0" }]
}
```

---

## Setup

### Tools (macOS)

```bash
git clone https://github.com/sakhsi0204/project2.git
cd project2
brew install $(grep -v '^#' requirements.txt)   # Java 25, Docker tools, Colima, k6

# Let macOS find Java 25, and Docker find Compose (no sudo needed)
mkdir -p ~/Library/Java/JavaVirtualMachines ~/.docker/cli-plugins
ln -sfn "$(brew --prefix)/opt/openjdk@25/libexec/openjdk.jdk" ~/Library/Java/JavaVirtualMachines/openjdk-25.jdk
ln -sfn "$(brew --prefix)/opt/docker-compose/bin/docker-compose" ~/.docker/cli-plugins/docker-compose

# First start only: creates the virtual machine that runs Docker
colima start --cpu 4 --memory 4 --disk 30 --network-address
```

After that, `colima start` before working and `colima stop` afterwards, which frees the 4 GB of memory it uses.

Tests start their own PostgreSQL and Kafka containers. Testcontainers needs to know where Colima's Docker is, so add these lines to `~/.zshrc`:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

### Run

```bash
# First time only: create .env, with two random API keys
cp .env.example .env
sed -i '' "s/^ADMIN_API_KEY=.*/ADMIN_API_KEY=$(openssl rand -hex 32)/" .env
sed -i '' "s/^DEMO_API_KEY=.*/DEMO_API_KEY=$(openssl rand -hex 32)/" .env

docker compose up -d --wait     # PostgreSQL, Kafka, Prometheus and Grafana
./mvnw spring-boot:run          # the app, on http://localhost:8080 (Ctrl+C to stop)
```

Check it from another terminal: `curl localhost:8080/actuator/health` should report `"status":"UP"`. Then open http://localhost:8080 to try the API in the browser: click **Enter API key** and paste a key from `.env`. The key stays in that browser tab.

`docker compose down` stops all four and keeps their data; adding `-v` deletes the data too. PostgreSQL reads the password only when it first creates its data, so after changing `DB_PASSWORD`, run `docker compose down -v`.

### Configuration (`.env`)

The app uses the `local` profile and reads `.env` unless `SPRING_PROFILES_ACTIVE` says otherwise.

Keep comments on their own lines: text after a value becomes part of it.

```ini
# In use now
DB_URL=jdbc:postgresql://localhost:5432/ledger
DB_USER=ledger
DB_PASSWORD=change-me
# At least 32 characters each; create with: openssl rand -hex 32
ADMIN_API_KEY=
DEMO_API_KEY=

# Optional: the largest transfer, deposit or hold; 100000000 paise = ₹10,00,000
LEDGER_MAX_TRANSFER_PAISE=100000000
# Optional: days until a hold expires
LEDGER_HOLD_EXPIRY_DAYS=7
# Optional: how transfers on the same account are kept apart, row or optimistic
LEDGER_LOCKING_STRATEGY=row
# Optional: where events go, kafka or in-process (no Kafka needed; for the live demo)
LEDGER_EVENT_PUBLISHER=kafka
# Optional: Kafka's address
KAFKA_BOOTSTRAP_SERVERS=localhost:9092
# Optional: requests per minute for each API key
LEDGER_RATE_LIMIT_PER_MINUTE=100
# Optional: plain-text logs (empty) or one JSON object per line (logstash)
LEDGER_LOG_FORMAT=
```

---

## Usage

### Make a transfer

```bash
API_KEY=$(grep ^DEMO_API_KEY= .env | cut -d= -f2)

curl -X POST http://localhost:8080/api/v1/transfers \
  -H "X-API-Key: $API_KEY" \
  -H "Idempotency-Key: 7f3c2a10-9b1e-4c55-8d0a-2e6f1b4c9d21" \
  -H "Content-Type: application/json" \
  -d '{"fromAccountId": "a1…", "toAccountId": "b2…", "amountPaise": 150000, "reference": "rent-dec"}'
```

Expected response (`201 Created`, IDs shortened):

```json
{
  "transferId": "t9…",
  "status": "POSTED",
  "amountPaise": 150000,
  "entries": [
    { "accountId": "a1…", "amountPaise": -150000 },
    { "accountId": "b2…", "amountPaise": 150000 }
  ],
  "createdAt": "2027-01-20T10:15:30Z"
}
```

Sending the same request again with the same key returns this same response and moves no money. For a new transfer, use a new key: `-H "Idempotency-Key: $(uuidgen)"`.

### Watch the events

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic ledger.events --from-beginning
```

Each transfer, deposit, hold and reversal appears as one line of JSON. Ctrl+C stops it. The notifications they led to are in the database:

```bash
docker compose exec postgres psql -U ledger -d ledger -c "select * from notifications order by id desc limit 10"
```

### Live demo

**https://payments-ledger-q2kd.onrender.com**

The demo key is `public-demo-key-for-the-live-ledger`. It is public on purpose and opens only the demo client's accounts. The page uses it by default and shows the sample accounts, whose balances are filled up again at every start. The money is pretend, and all visitors share the accounts, so don't enter real personal details.

The free server sleeps after 15 minutes without visitors, so the first request after that takes a minute or more. The image contains a Java start-up cache, which halved the start-up time in a test with the same small limits.

To deploy your own copy:

1. **Neon:** create a project with PostgreSQL 18 in the Singapore region. Under **Connect**, turn **Connection pooling** off, because the database migrations need a direct connection. Note the host and the password.
2. **Render:** choose **New > Blueprint** and this repository. It reads `render.yaml` and asks for `DB_HOST` and `DB_PASSWORD`; the admin key is created by Render and stays there.
3. Open the address Render shows.

If your Neon database or user has another name than `neondb` and `neondb_owner`, add `DB_NAME` or `DB_USER` in Render.

### Monitoring

With the app and Docker Compose running, open the Grafana dashboard at http://localhost:3000. It loads by itself, needs no sign-in, and turns red when reconciliation finds a mismatch. Prometheus reads the app's metrics every 5 seconds, using the admin key from `.env`; its own page is http://localhost:9090. After changing that key, run `docker compose up -d` again.

| Metric | Shows |
|---|---|
| `ledger_transfers_total` | Transfers, by result: posted, refused, conflict (given up after the last retry) or error |
| `ledger_transfer_latency_seconds` | Time to handle a transfer, retries included |
| `ledger_lock_retries_total` | Retries caused by lock conflicts |
| `ledger_idempotent_replays_total` | Repeated requests answered from storage |
| `ledger_outbox_lag_seconds` | Time from the money movement to its event being sent |
| `ledger_outbox_oldest_unsent_seconds` | Age of the oldest event still waiting; grows while Kafka is down |
| `ledger_outbox_dead_letters_total` | Events that failed 10 times |
| `ledger_reconciliation_mismatches` | Mismatches in the last run, also after a restart; 0 is healthy |

The front page draws the same numbers itself under **Monitoring**: the last 15 minutes, kept in the app's memory, so it also works on the live server. It shows totals only, never an account or a client, and needs no key. `LEDGER_PUBLIC_METRICS=false` turns it off; that is the default outside the local and demo profiles.

**A public Grafana for the live demo.** Prometheus can't reach a free server that sleeps, so there the app sends its metrics to [Grafana Cloud](https://grafana.com/products/cloud/) itself, on the free plan:

1. Create a Grafana Cloud account and stack. In the stack's **OpenTelemetry** tile, create a token and note the endpoint and the `Authorization` value.
2. Run `monitoring/cloud-dashboard.sh`. In Grafana, import `target/grafana-cloud.json` under **Dashboards > New > Import**.
3. Open the dashboard, click **Share > Share externally**, choose **Anyone with the link** and copy the link.
4. In Render, add these to the service under **Environment**:

| Variable | Value |
|---|---|
| `GRAFANA_OTLP_ENABLED` | `true` |
| `GRAFANA_OTLP_URL` | The endpoint, followed by `/v1/metrics` |
| `GRAFANA_OTLP_AUTH` | `Basic ` and the token text, with a normal space and not `%20`. Keep it secret |
| `LEDGER_GRAFANA_URL` | The link from step 3. The front page then shows an **Open Grafana** button |

**Logs:** every response has an `X-Request-Id` header, and every log line of that request carries the same ID and the client's ID. Callers can send their own `X-Request-Id`. Each request is logged as one line, without its body or API key. Logs are JSON, one object per line; only on a laptop are they plain text, unless `LEDGER_LOG_FORMAT=logstash` is set.

---

## Testing

```bash
./mvnw test      # unit tests: fast, no Docker needed
./mvnw verify    # everything: unit tests, then integration tests on real containers
./mvnw verify -Pstress                              # a million transfers with each locking strategy; about half an hour
./mvnw verify -Pstress -Dstress.transfers=20000     # a short version of it
```

Unit test classes end in `Test`, integration tests in `IT`. The integration tests run twice, once with each locking strategy. The coverage report is written to `target/site/jacoco/index.html`.

| Test type | Tools | What it proves |
|---|---|---|
| Unit | JUnit, AssertJ | Business rules: limits, holds, reversals, validation |
| Integration | Testcontainers, Spring Boot Test | The full path from API to database to event, on real PostgreSQL and Kafka |
| API contract | MockMvc | Every endpoint's status codes and error codes |
| Random sequences | JUnit with logged seeds | Random sequences of requests, some sent twice, always match a simple in-memory model of the business rules, and never break an invariant. Each run tries 500 new sequences of 20 steps per locking strategy |
| Concurrency stress | JUnit, 64 threads | Zero drift and no deadlocks with both locking strategies |
| Idempotency | Parallel duplicate requests | One movement, identical responses, 409 for a changed body |
| Crash recovery | A separate copy of the app, killed while it publishes 1,500 events and then restarted | The event is delivered after restart, with no duplicate notification |
| Load | k6 | The throughput and latency numbers below |

The coverage target is at least 80% on the ledger logic. The long stress and load tests are separate and started by hand.

A failed random sequence prints its steps and its seed. To repeat it, run `./mvnw verify -Dit.test=RandomSequenceIT -Drandom.seed=<seed>`; `-Drandom.sequences=5000` makes a longer run.

---

## Results

Real numbers, including the targets that were missed. They were measured on a laptop with Docker; the live server is for trying the API, not for benchmarks.

### Correctness

| Test | Setup | Target | Result |
|---|---|---|---|
| Stress, row locking | 1,000,000 random transfers, 1,000 accounts, 64 threads | Zero drift, 0 mismatches | ✅ Zero drift, 0 mismatches, no deadlocks; 269,373 other attempts refused for lack of money |
| Stress, optimistic locking | Same | Zero drift, 0 mismatches | ✅ Zero drift, 0 mismatches, no deadlocks; 273,538 other attempts refused for lack of money, 1,560 requests sent again after `CONCURRENT_UPDATE` |
| Duplicate requests | 1,000 transfers over HTTP, each sent 10 times at once with the same key; with both locking strategies | Money moves exactly once | ✅ Exactly 1,000 transfers with each strategy; all copies got the same answer |
| Crash recovery | App killed between commit and publish | Event published after restart, handled once | ✅ Killed with 1,500 events committed but not marked as sent, 101 of them already handled: after the restart, exactly 1,500 notifications |

The stress runs used an Apple M1 laptop with 8 GB of memory, and PostgreSQL in a Docker VM with 4 CPUs and 4 GB. They took 682 s with row locking (1,465 transfers per second) and 834 s with optimistic locking (1,199 per second). These speeds are not a benchmark: the test calls the service directly, without HTTP, and its database doesn't wait for the disk.

### Performance

k6, 5 minutes per row after a 20-second warm-up, 1,000 accounts, up to 100 transfers at once. Every row starts with an empty database, and reconciliation found 0 mismatches after each one. **Targets for the spread-out loads:** at least 500 transfers/sec, p95 under 50 ms, and outbox lag p95 under 2 s.

| Load | Locking | Transfers/sec | p50 | p95 | p99 | Retries | Errors | Outbox lag p95 |
|---|---|---|---|---|---|---|---|---|
| Steady: 500 sent per second | Row | 496 | 11 ms | 114 ms | 260 ms | 0 | 0 | 0.36 s |
| Steady: 500 sent per second | Optimistic | 476 | 17 ms | 260 ms | 482 ms | 2,577 | 0 | 1.43 s |
| Full speed, spread across accounts | Row | 652 | 142 ms | 248 ms | 345 ms | 0 | 0 | 2.15 s |
| Full speed, spread across accounts | Optimistic | 569 | 159 ms | 308 ms | 445 ms | 4,109 | 0 | 2.15 s |
| Full speed, 50% on one hot account | Row | 404 | 240 ms | 335 ms | 429 ms | 0 | 0 | 8.59 s |
| Full speed, 50% on one hot account | Optimistic | 242 | 233 ms | 612 ms | 841 ms | 110,815 | 26,687 (27%) | 0.20 s |

- **Throughput: target met.** At full speed the app makes 652 transfers per second with row locking and 569 with optimistic locking.
- **Response time: target missed.** At 500 per second, half of the transfers take 11 ms or less with row locking, but p95 is 114 ms because of slow moments of 10 to 30 seconds. One checkpoint of the database explains only some of them; the rest are not explained yet. At full speed 100 users always wait in line, so those rows show the limit and not a normal response time.
- **Outbox lag: met at 500 per second, just missed at full speed** (2.15 s).
- **Row locking is the default.** It was faster under every load. On a hot account the difference is large: with optimistic locking, 27% of the transfers still conflicted after three retries and got `409 CONCURRENT_UPDATE`. No money moved for those, and the client can send them again.

Everything ran on one Apple M1 laptop with 8 GB of memory: k6, the app, and PostgreSQL and Kafka in a Docker VM with 4 CPUs and 4 GB. They competed for the same processor, and short runs of the same test differed noticeably, so small differences between rows mean little. A pool of 20 or 30 database connections was not clearly better than the default 10.

To repeat it, run `load-tests/run.sh` (about an hour) or `load-tests/run.sh 20` for a quick version with 20 seconds per row. It uses its own containers and ports and doesn't touch your data. The numbers are saved in `target/`.

---

## Design Decisions

The first three each get a decision record in `docs/adr/`.

- **Why whole paise?** Floating-point numbers can't represent most decimal amounts exactly, so small errors build up. Integers are exact.
- **Why two locking strategies?** Row locking makes competing transfers wait; optimistic locking lets them proceed and retries on conflict. Which is better depends on how often transfers hit the same account, so the project measures both. Row locking won under every load, so it is the default.
- **Why an outbox?** The database and Kafka can't commit together. Publishing directly could lose an event after a crash, or announce a transfer that was rolled back. Saving the event with the entries avoids both. An event may be sent twice, so consumers skip duplicates.
- **Why double-entry bookkeeping?** Every movement has two sides that sum to zero, so missing or invented money shows up as a non-zero total.
- **Why cache the balance?** Summing every entry on each request gets slower as history grows. The cached balance is fast, and reconciliation checks it against the entries.
- **Why reversals instead of deletes?** The history stays complete: both the mistake and its correction remain visible.
- **Why one application?** Keeping the ledger in one database lets a transfer be a single local transaction. Microservices would add distributed failures without helping the goal.

---

## Limitations

These apply to the finished design.

- Not for real money: there is no bank, UPI or KYC integration.
- One currency only (Indian rupees).
- All writes go through one PostgreSQL database, which limits throughput. Transfers on one hot account can't run in parallel.
- Events with the same key are sent one at a time to keep their order: about 130 per second for one very busy account in a first check on an M1 laptop. Different accounts don't wait for each other.
- The live demo uses the in-process publisher, so it doesn't show Kafka.
- Idempotency keys expire after 24 hours; a retry after that counts as a new request.
- Reconciliation reports problems but doesn't fix them.
- Rate limits are counted in memory, so they start afresh after a restart, and several servers would each count on their own. Requests without a valid key are refused, but not limited.

---

## Build log

Work from top to bottom. A step is done when its "Done when" check passes. Every step adds its own tests, and all tests from earlier steps must still pass: run `./mvnw verify` before finishing. Then mark it ✅ and note anything learned, as well as any change to the sections above.

| # | Component | Done when | Status |
|---|---|---|---|
| 1 | Project setup: Spring Boot app class, profiles, Docker Compose with PostgreSQL, `.gitignore`, `.env.example`, CI with secret scanning | The app starts, `/actuator/health` is up | ✅ Done: 11 tests |
| 2 | Flyway schema for the core tables, and the External funding account | Migrations run on an empty database in Testcontainers | ✅ Done: 33 tests in total. Added `transaction_id` to `outbox_events`, so the database can refuse a second event |
| 3 | Accounts, deposits and transfers with row locking; the outbox row is saved in the same transaction | Invariants 1–5 and 7 have passing tests; opposite transfers don't deadlock | ✅ Done: 64 tests in total. The concurrency tests were checked by breaking the locking on purpose: they fail without the row lock, and deadlock when accounts are locked in the wrong order |
| 4 | Validation, error format and Swagger UI | Contract tests cover every endpoint and error code so far | ✅ Done: 105 tests in total |
| 5 | API keys, roles and account ownership; first admin key from `ADMIN_API_KEY`; remove the temporary `LocalAccessConfig` | A client can't see or use another client's account or an admin route | ✅ Done: 124 tests in total |
| 6 | Idempotent requests | 10 parallel copies of a request move money once; a changed body returns 409 | ✅ Done: 141 tests in total |
| 7 | Holds with a destination account: create, capture, release, expiry job | Held money can't be spent; a partial capture releases the rest | ✅ Done: 167 tests in total. Added `hold_id` to `transactions`, so each hold can be traced and the database can refuse a second ending |
| 8 | Reversals | A second reversal is refused, as is one the receiver can't cover or that involves a frozen account | ✅ Done: 178 tests in total |
| 9 | Statements | Pages have no gaps or repeats while new entries arrive; running balances are right | ✅ Done: 200 tests in total. Added `balance_after_paise` to `entries`, so a page can be read without adding up the whole history. Also limited deposits and request size, and refused amounts sent as text |
| 10 | Optimistic locking and the strategy setting | The same test suite passes with both strategies | ✅ Done: 209 tests in total (62 unit, 147 integration); the integration tests run once with each strategy |
| 11 | Random-sequence tests and the 1,000,000-transfer stress test | Zero drift with both strategies | ✅ Done: 210 tests in total (62 unit, 148 integration), plus the stress test. Both new tests were checked by adding bugs on purpose: they found every one |
| 12 | Outbox publisher: Kafka and in-process, retries, dead-letter topic | Events reach Kafka; with several workers, events with the same key stay in order and none is sent twice in normal operation | ✅ Done: 219 tests in total (63 unit, 156 integration). Also tried by hand with Kafka stopped and with the app killed: every event arrived. Added `next_attempt_at` and `dead_lettered_at` to `outbox_events` |
| 13 | Notifications consumer and table, crash-recovery test | An event survives a crash and produces one notification | ✅ Done: 245 tests in total (83 unit, 162 integration). The crash test kills a real process; it fails if events are marked as sent before they are sent |
| 14 | Reconciliation: nightly, on demand, at startup if a run was missed; stored reports | A deliberately corrupted balance is reported and left unchanged; a missed run happens at startup | ✅ Done: 261 tests in total (87 unit, 174 integration). A run over 500,000 transfers took about 3 s |
| 15 | Rate limiting | Going over the limit returns 429 with `Retry-After` | ✅ Done: 270 tests in total (91 unit, 179 integration). Also tried by hand: of 131 quick requests, exactly 100 got through |
| 16 | Metrics, JSON logs with request IDs, Grafana dashboard | The dashboard loads by itself and shows every ledger metric | ✅ Done: 285 tests in total (101 unit, 184 integration). One test compares the dashboard with the app's metrics, so neither can miss one. Also tried by hand: a corrupted balance turned the dashboard red. Added `ledger_outbox_oldest_unsent_seconds` |
| 17 | k6 load tests for both strategies | The results tables hold real numbers and the hardware used | ✅ Done: over 500 transfers per second, but p95 missed its 50 ms target. Added a steady load, because 100 users at full speed can't show a normal response time. Still 285 tests in total |
| 18 | Live demo on Render + Neon, with sample data | Anyone can make a transfer in the browser with the demo key | ✅ Done: 300 tests in total (106 unit, 194 integration). Tried on the live server: a transfer sent twice moved the money once, and the demo key was refused on admin routes. The front page then replaced Swagger UI as the way in; it follows a transfer through the ledger and draws live charts of the app's own metrics. Tests check that it explains every error code, shows the same results as this README, and loads nothing from other sites |
| 19 | Decision records, licence, screenshots, demo GIF, final README | Everything in the checklist below is ticked | ⬜ To do |

### Definition of done

- [ ] Every endpoint in the API table works and appears on the front page
- [ ] All seven invariants have passing tests
- [x] The 1,000,000-transfer stress test passes with zero drift for both locking strategies
- [x] Duplicate-request and crash-recovery tests pass
- [x] Reconciliation runs nightly and on demand, and stores its report
- [x] Events reach Kafka locally, and the consumer skips duplicates
- [ ] All tests pass, with coverage reported
- [x] The live demo works on Render + Neon with a public demo key
- [x] The Grafana dashboard shows all ledger metrics during a load test
- [ ] This README has the architecture diagram, real results, a dashboard screenshot and a demo GIF
- [ ] Three decision records are written
- [ ] No secret appears anywhere in the Git history

### Stretch goals

Only after everything above is complete:

- A small React + TypeScript admin page: accounts, recent transfers, latest reconciliation
- Webhooks to clients, signed with HMAC and retried on failure
- Distributed tracing with OpenTelemetry
- Kubernetes manifests, tested locally with kind
- Rebuilding every balance from the entries alone, timed and compared with the cached balances

---

## Author

**Sakshi Gautam**
