# 🏗️ SafeAI Wallet API — System Architecture

The wallet runs as a single Java 21 process on `127.0.0.1:8080`. It stores balances in whole INR paise. Two rules guide the design. A transfer must change both balances together, and retrying a successful deposit or transfer with the same key must move money only once.

## Table of Contents

1. [High-Level Architecture](#1-high-level-architecture)
2. [Project Structure](#2-project-structure)
3. [Request Processing](#3-request-processing)
4. [Transfer Transaction](#4-transfer-transaction)
5. [Database Schema](#5-database-schema)
6. [Idempotency and Retries](#6-idempotency-and-retries)
7. [API and Error Contracts](#7-api-and-error-contracts)
8. [Concurrency and Restart Tests](#8-concurrency-and-restart-tests)
9. [Current Limitations](#9-current-limitations)

## 1. High-Level Architecture

Spring Boot 3.5.16 provides the HTTP server, JSON parsing and transaction management. The application uses Spring JDBC to run SQL directly against H2.

```mermaid
flowchart LR
    Client["HTTP client"] --> MVC["Spring MVC and Jackson"]
    MVC --> C["WalletController"]
    C -->|Create or read| S["WalletService"]
    C -->|Deposit or transfer| I["Idempotency"]
    I -->|New operation| S
    I -->|Request keys| J["JdbcClient"]
    S -->|Account balances| J
    J --> DB[("H2 file")]
    MVC -.->|Exceptions| E["ApiErrors"]
    E -->|JSON error| Client
```

| Component | Responsibility |
| --- | --- |
| [WalletController](src/main/java/com/amanxdeep/wallet/WalletController.java) | Maps the four routes, defines the request and response records, and builds signatures for money movements. |
| [WalletService](src/main/java/com/amanxdeep/wallet/WalletService.java) | Creates accounts, reads balances, locks rows and checks funds and overflow before completing writes. |
| [Idempotency](src/main/java/com/amanxdeep/wallet/Idempotency.java) | Coordinates a request key with its balance changes and replays the saved result on a matching retry. |
| [ApiErrors](src/main/java/com/amanxdeep/wallet/ApiErrors.java) | Converts parsing, business and database failures into HTTP responses with a single `error` field. |

## 2. Project Structure

```text
src/
├── main/
│   ├── java/com/amanxdeep/wallet/
│   │   ├── SafeAiWalletApiApplication.java
│   │   ├── WalletController.java
│   │   ├── WalletService.java
│   │   ├── Idempotency.java
│   │   └── ApiErrors.java
│   └── resources/
│       ├── application.properties
│       └── schema.sql
└── test/java/com/amanxdeep/wallet/
    ├── WalletApiTests.java
    ├── IdempotencyTests.java
    ├── ConcurrencyTests.java
    └── RestartTests.java
```

[application.properties](src/main/resources/application.properties) configures the loopback address, database URL, schema initialization and JSON parsing. The [Maven build](pom.xml) defines the Java version and dependencies.

## 3. Request Processing

Spring MVC binds deposit and transfer bodies to Java records. Jackson rejects missing or null fields, unknown or duplicate properties, trailing content, quoted numbers and fractional amounts. The service checks that IDs and amounts are positive and that a transfer uses two distinct accounts.

```mermaid
flowchart TD
    A["Deposit or transfer"] --> B{"Valid JSON and fields?"}
    B -->|No| Bad["400 Bad Request"]
    B -->|Yes| K{"Idempotency-Key supplied?"}
    K -->|No| W["Run wallet operation"]
    K -->|Yes| V{"Nonblank and at most 128 characters?"}
    V -->|No| Bad
    V -->|Yes| Insert{"Insert key in transaction"}
    Insert -->|Inserted| W
    Insert -->|Duplicate| Match{"Same operation, IDs and amount?"}
    Match -->|Yes| Replay["Return saved 204"]
    Match -->|No| Conflict["409 Conflict"]
    W -->|Success| Commit["Commit and return 204"]
    W -->|Failure| Rollback["Roll back and return error"]
```

Account creation and balance lookup bypass the key check. Creation inserts a row with the default balance and reads its generated ID. A balance lookup uses a plain `SELECT` without taking a write lock.

## 4. Transfer Transaction

Suppose account **9** holds **1,000 paise** and sends **300** to account **2**, which starts at zero. The service locks **2 first**, even though **9** is the sender. A simultaneous transfer in the opposite direction requests the same locks in the same order. This avoids a cycle where each transfer holds one row and waits for the other.

```mermaid
sequenceDiagram
    participant C as WalletController
    participant I as Idempotency
    participant S as WalletService
    participant DB as H2
    C->>I: Transfer 300 from 9 to 2
    opt New request with a key
        I->>DB: Insert key, signature and status in transaction
    end
    I->>S: transfer(9, 2, 300)
    S->>S: Check amount and distinct accounts
    S->>DB: SELECT account 2 FOR UPDATE
    DB-->>S: 0 paise
    S->>DB: SELECT account 9 FOR UPDATE
    DB-->>S: 1000 paise
    S->>S: Check available funds
    S->>DB: Set account 9 to 700
    S->>S: Check destination capacity
    S->>DB: Set account 2 to 300
    Note over I,DB: Spring commits both updates and any new key together
    I-->>C: 204 No Content
```

### Locks and rollback

`WalletService.transfer` and `deposit` use `@Transactional`. For a keyed request, the service joins the transaction opened by `TransactionTemplate` in `Idempotency.execute`. Without a key, the service starts the transaction itself.

The service uses the following SQL for each locked balance read and each write.

```sql
SELECT balance_paise FROM accounts WHERE id = ? FOR UPDATE;
UPDATE accounts SET balance_paise = ? WHERE id = ?;
```

H2 holds row locks until commit or rollback. A competing locking read waits for the writer to finish, subject to the lock timeout. Once it acquires the lock, it reads the current balance. A deposit locks only the account it credits.

| Failure | When detected | Result |
| --- | --- | --- |
| Missing account | During the two locking reads | Neither balance has been written. |
| Insufficient funds | After both reads, before the debit | Both balances stay unchanged. |
| Destination overflow | After the debit, before the credit | The exception rolls back the debit and any new request key. |

The credit check compares the existing balance with `Long.MAX_VALUE - amount` before adding. This prevents the addition itself from overflowing.

## 5. Database Schema

The application opens `jdbc:h2:file:./data/wallet`. H2 stores the database in `./data/wallet.mv.db` relative to the working directory. Spring runs [schema.sql](src/main/resources/schema.sql) on startup. Both tables use `CREATE TABLE IF NOT EXISTS`, so restarting from the same directory preserves their rows.

```sql
CREATE TABLE IF NOT EXISTS accounts (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    balance_paise BIGINT NOT NULL DEFAULT 0 CHECK (balance_paise >= 0)
);

CREATE TABLE IF NOT EXISTS idempotency_keys (
    request_key VARCHAR(128) PRIMARY KEY,
    signature VARCHAR(80) NOT NULL,
    status SMALLINT NOT NULL
);
```

```mermaid
erDiagram
    accounts {
        BIGINT id PK "Generated identity"
        BIGINT balance_paise "Default zero, nonnegative"
    }
    idempotency_keys {
        VARCHAR request_key PK "Up to 128 characters"
        VARCHAR signature "Up to 80 characters"
        SMALLINT status "Successful HTTP status"
    }
```

- **Accounts** hold current balances. Java `long` maps to SQL `BIGINT`. The database enforces `NOT NULL` and `CHECK (balance_paise >= 0)`.
- **Idempotency keys** store the operation and numeric inputs in a signature. The two tables have no foreign key between them. The transaction binds the key to the balance changes.

## 6. Idempotency and Retries

A client can send an `Idempotency-Key` header on deposits and transfers. The primary key is shared across both routes. The controller builds a signature from parsed values, so JSON whitespace and field order do not affect matching.

| Request | Stored signature |
| --- | --- |
| Deposit 1,000 paise into account 9 | `deposit:9:1000` |
| Transfer 300 paise from account 9 to account 2 | `transfer:9:2:300` |

For a new key, the transaction inserts the key, signature and status before running the wallet operation. Both endpoints return an empty `204`, so the status is the complete response to replay.

- **Same key and signature** — the service returns the saved status without executing the operation again.
- **Same key with different inputs** — the service returns `409 Conflict`. The original key and balances stay unchanged.
- **Concurrent requests** — the primary key makes a competing insert wait for the first transaction. If it commits, the duplicate request reads the saved result after its own insert fails. If it rolls back, the competing request can claim the key.
- **Failed operation** — rollback removes the new key along with any balance changes. A client can reuse that key.

## 7. API and Error Contracts

The default base URL is `http://127.0.0.1:8080`. Account IDs are positive integers. Amounts range from 1 to 9,223,372,036,854,775,807 paise.

| Method | Route | Input | Success |
| --- | --- | --- | --- |
| `POST` | `/accounts` | No body required | `201 Created` with the new account and a `Location` header pointing to its balance |
| `GET` | `/accounts/{id}/balance` | Account ID in the path | `200 OK` with the current balance |
| `POST` | `/accounts/{id}/deposits` | `{"amountPaise":1000}` | `204 No Content` |
| `POST` | `/transfers` | `{"fromAccountId":9,"toAccountId":2,"amountPaise":300}` | `204 No Content` |

After the example transfer, reading account 9 returns the following JSON.

```json
{"accountId":9,"balancePaise":700}
```

Attempting to transfer another 701 paise from account 9 returns `409 Conflict`.

```json
{"error":"Insufficient funds"}
```

| Status | Example causes |
| --- | --- |
| `400 Bad Request` | Malformed JSON, invalid amount or ID, self-transfer, invalid key |
| `404 Not Found` | No account exists for the supplied positive ID |
| `406 Not Acceptable` | [Account creation](src/main/java/com/amanxdeep/wallet/WalletController.java) produces JSON. Spring MVC rejects an incompatible `Accept` header before creating the account. |
| `409 Conflict` | Insufficient funds, balance overflow or conflicting key reuse |
| `503 Service Unavailable` | [ApiErrors.databaseBusy](src/main/java/com/amanxdeep/wallet/ApiErrors.java) handles `TransientDataAccessException`. |
| `500 Internal Server Error` | Unexpected failure. The handler logs the exception and returns a generic message. |

See the [README](README.md) for startup commands and runnable requests.

## 8. Concurrency and Restart Tests

| Test suite | What it checks |
| --- | --- |
| [WalletApiTests](src/test/java/com/amanxdeep/wallet/WalletApiTests.java) | HTTP responses, strict parsing, rollback on overflow and competing attempts to spend 75 paise from a 100-paise balance. Only one can succeed. |
| [IdempotencyTests](src/test/java/com/amanxdeep/wallet/IdempotencyTests.java) | Replay on both routes, conflicting inputs, key validation, reuse after rollback and simultaneous retries. |
| [ConcurrencyTests](src/test/java/com/amanxdeep/wallet/ConcurrencyTests.java) | Eight threads make 800 transfers in both directions. Two accounts start at 1,000 paise each and finish at 600 and 1,400. Both remain nonnegative and the total stays at 2,000. |
| [RestartTests](src/test/java/com/amanxdeep/wallet/RestartTests.java) | Two successive Spring contexts open the same temporary H2 file. The second verifies the balances and retries both original keys without applying the changes again. |

The first three suites use in-memory H2. The restart test uses a temporary directory. All four keep test data separate from the application's database.

## 9. Current Limitations

- The service binds to loopback and assumes a single process owns the H2 file.
- Anyone with access to the API can act on any account. There is no authentication or ownership check.
- Deposits simulate funding. The service has no external payment provider.
- Requests without a key can apply again on retry. Account creation has no replay protection.
- Successful keys have no expiry. The key table grows with each new keyed operation.
- Balances and retry records cannot reconstruct a full transaction history. The service has no ledger or reconciliation process.
