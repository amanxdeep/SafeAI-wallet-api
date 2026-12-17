# 💸 Wallet API

Create accounts, simulate deposits, transfer funds and read balances in whole paise.

> **Scope**
>
> This take-home demo runs locally and simulates money movement. It is not a production wallet.

## 🎯 Overview

| Setting | Value |
| --- | --- |
| Language | Java 21 |
| Framework | Spring Boot 3.5.16 |
| Database | File-backed H2 at `./data/wallet.mv.db` |
| Base URL | `http://127.0.0.1:8080` |
| API base path | `/` |

## ✨ Features

### 💳 Wallet operations

- Create an account with a generated numeric ID and a zero balance.
- Deposit a positive amount, transfer funds between accounts and check either balance.
- Store amounts as whole paise. For example, ₹10 is `1000` paise.

### 🛡️ Input and data integrity

- Accept JSON integers from 1 to 9,223,372,036,854,775,807 for `amountPaise`.
- Reject missing, null, quoted or fractional amounts, unknown or duplicate fields and trailing JSON.
- Refuse self-transfers, overdrafts and balance overflow. A failed transfer leaves both balances unchanged.

### 🔑 Safe retries (idempotency)

- Send an optional `Idempotency-Key` with a deposit or transfer to retry it safely.
- Keep successful keyed requests and balances across restarts.

## 🏗️ Architecture and design

See the [system architecture](ARCHITECTURE.md) for diagrams, the database schema and a step-by-step transfer example.

| Class | Responsibility |
| --- | --- |
| `WalletController` | Maps HTTP requests to Java records and returns account details or an empty success response. |
| `WalletService` | Uses Spring JDBC's `JdbcClient` to read and update accounts. Its `@Transactional` methods handle deposits and transfers. |
| `Idempotency` | Uses `TransactionTemplate` to commit the key and the balance changes together. |
| `ApiErrors` | Maps validation, service and database failures to HTTP statuses and JSON error messages. |

Transfers lock both account rows with `SELECT ... FOR UPDATE`, taking the smaller ID first in either direction. If another writer holds a lock, H2 waits and rereads the row after acquiring it. The shared lock order prevents two opposite transfers from each holding the row the other needs.

## 💻 Technology stack

| Area | Tools |
| --- | --- |
| HTTP and JSON | Spring Web MVC and Jackson |
| Persistence | Spring JDBC and H2 |
| Testing | JUnit 5, Spring Boot Test, MockMvc and AssertJ |
| Build | Maven Wrapper |

## 🛠️ Prerequisites

Install JDK 21 and Git. Make sure `java` is on your PATH. The included Maven Wrapper downloads Maven on first use.

## 📦 Quick start

Clone the repository and enter its directory.

```sh
git clone https://github.com/amanxdeep/SafeAI-wallet-api.git
cd SafeAI-wallet-api
```

Run the first command to start the API. Run the second in another terminal from the same directory to test it.

**Windows PowerShell**

```powershell
.\mvnw.cmd spring-boot:run
.\mvnw.cmd test
```

**macOS / Linux**

```bash
./mvnw spring-boot:run
./mvnw test
```

The API listens at `http://127.0.0.1:8080`. Stop it with Ctrl+C. The startup command and test suite have been verified on Windows.

## 📋 REST API

| Method | Path | Purpose | Success |
| --- | --- | --- | --- |
| POST | `/accounts` | Create an account | 201 Created |
| POST | `/accounts/{id}/deposits` | Simulate a deposit | 204 No Content |
| POST | `/transfers` | Transfer funds | 204 No Content |
| GET | `/accounts/{id}/balance` | Read a balance | 200 OK |

### Create an account

```http
POST /accounts
```

```http
HTTP/1.1 201 Created
Location: /accounts/1/balance
Content-Type: application/json

{"accountId":1,"balancePaise":0}
```

Create a second account for the transfer. The examples below assume the returned IDs are 1 and 2.

### Deposit funds

```http
POST /accounts/1/deposits
Content-Type: application/json

{"amountPaise":1000}
```

```http
HTTP/1.1 204 No Content
```

### Transfer funds

```http
POST /transfers
Content-Type: application/json
Idempotency-Key: example-transfer-1

{"fromAccountId":1,"toAccountId":2,"amountPaise":300}
```

```http
HTTP/1.1 204 No Content
```

### Read a balance

```http
GET /accounts/1/balance
```

```http
HTTP/1.1 200 OK
Content-Type: application/json

{"accountId":1,"balancePaise":700}
```

### Run the full flow in PowerShell

This example creates two accounts, deposits 1,000 paise and submits the same 300-paise transfer twice. The final balances should be 700 and 300 paise.

```powershell
$api = 'http://127.0.0.1:8080'
$source = Invoke-RestMethod -Method Post -Uri "$api/accounts"
$destination = Invoke-RestMethod -Method Post -Uri "$api/accounts"
Invoke-RestMethod -Method Post -Uri "$api/accounts/$($source.accountId)/deposits" `
    -ContentType 'application/json' -Body '{"amountPaise":1000}'

$transfer = @{
    fromAccountId = $source.accountId
    toAccountId = $destination.accountId
    amountPaise = 300
} | ConvertTo-Json
$headers = @{ 'Idempotency-Key' = [guid]::NewGuid().ToString() }
1..2 | ForEach-Object {
    Invoke-RestMethod -Method Post -Uri "$api/transfers" -Headers $headers `
        -ContentType 'application/json' -Body $transfer
}
Invoke-RestMethod -Uri "$api/accounts/$($source.accountId)/balance"
Invoke-RestMethod -Uri "$api/accounts/$($destination.accountId)/balance"
```

### Try a replay and a refused transfer with curl

Run this block in Bash with `curl` and `sed`. It reads the generated IDs from the creation responses. Both keyed requests should return 204. The separate request for 701 paise should return 409 because the sender has only 700 left.

```bash
api=http://127.0.0.1:8080
create_account() {
  curl -fsS -X POST "$api/accounts" | sed -n 's/.*"accountId":\([0-9]*\).*/\1/p'
}
from=$(create_account)
to=$(create_account)

curl -sSi -X POST "$api/accounts/$from/deposits" \
  -H 'Content-Type: application/json' -d '{"amountPaise":1000}'

key="demo-transfer-$from-$to"
for attempt in 1 2; do
  curl -sSi -X POST "$api/transfers" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: $key" \
    -d "{\"fromAccountId\":$from,\"toAccountId\":$to,\"amountPaise\":300}"
done

curl -sSi -w '\n' -X POST "$api/transfers" \
  -H 'Content-Type: application/json' \
  -d "{\"fromAccountId\":$from,\"toAccountId\":$to,\"amountPaise\":701}"

curl -sSi -w '\n' "$api/accounts/$from/balance"
curl -sSi -w '\n' "$api/accounts/$to/balance"
```

## 🔑 Idempotency

Use a fresh, nonblank `Idempotency-Key` of 1–128 characters for each new deposit or transfer. Keys are shared across both operations. Account creation has no retry protection.

| Situation | Result |
| --- | --- |
| First successful request | The key, operation, account IDs, amount and 204 status commit with the balance changes. |
| Same key and same inputs | The saved 204 response is returned with an empty body. No money moves again. |
| Same key with a different operation, account or amount | 409 Conflict. |
| Two identical requests arrive together | The primary key on `idempotency_keys` lets one insert win. The other request waits and replays the committed result. |
| The transaction rolls back | The key remains available for another attempt. |

## ⚠️ Errors

An overdraft returns `409 Conflict` with this JSON body.

```json
{"error":"Insufficient funds"}
```

The code below is the HTTP status code. The JSON body contains only `error`.

| Status | Code | Meaning |
| --- | --- | --- |
| Bad Request | 400 | Invalid JSON, invalid amount, nonpositive ID or self-transfer |
| Not Found | 404 | An account with the specified positive ID does not exist |
| Method Not Allowed | 405 | Unsupported HTTP method for the route |
| Not Acceptable | 406 | The requested response format is unavailable |
| Conflict | 409 | Insufficient funds, balance overflow or conflicting reuse of a key |
| Unsupported Media Type | 415 | Unsupported request content type |
| Internal Server Error | 500 | Unexpected server failure |
| Service Unavailable | 503 | Transient database failure |

## 💾 Storage and transaction semantics

H2 stores account IDs and balances in `accounts` and retry records in `idempotency_keys`. Restarting from the same directory reopens `./data/wallet.mv.db`.

1. The transfer transaction locks both accounts and reads their balances.
2. It refuses the transfer if the sender lacks funds. Otherwise it debits the sender, checks for overflow and credits the recipient.
3. Both updates commit together. A failure after the debit rolls it back. H2 releases the locks at commit or rollback.

The database also enforces `CHECK (balance_paise >= 0)`.

## ✅ Tests

- **`WalletApiTests`** covers all four endpoints, strict input validation, competing transfers and overflow rollback. `createsAccountsDepositsMoneyAndTransfersIt` checks a successful transfer. `refusesAnOverdrawWithoutChangingEitherBalance` checks 409 and verifies both balances stay unchanged.
- **`IdempotencyTests`** covers deposit and transfer replays, conflicting payloads, key validation, rollback and simultaneous retries.
- **`ConcurrencyTests`** runs `concurrentTransfersInBothDirectionsPreserveEveryPaise`. Eight threads make 800 transfers in both directions. The test checks that the final balances are 600 and 1,400 paise, preserving all 2,000 paise.
- **`RestartTests`** runs `balancesAndIdempotencyKeysSurviveRestart`. It reopens a temporary H2 file and retries both operations to verify that balances and keys survive. The other suites use in-memory H2.

## 🧭 Limitations

This single-process demo has no authentication or account ownership checks. Deposits are simulated. The wallet stores current balances and retry records without an audit ledger.

## 🔧 What I'd change

The wallet only stores each account's current balance, so there is no record of how it got there. With more time I'd add a transactions ledger table, where every deposit and transfer is written as a row in the same database transaction that changes the balances. That would let me audit any account, recompute its balance from history, and detect drift. It would also make idempotent replays easier to reason about.

## 💡 Note for frty2

Clients retry requests, and retried writes are where duplicate records come from. The same Idempotency-Key approach used here could make submissions to inspection APIs and messages arriving through channel integrations safe to retry, so a flaky network never creates a duplicate inspection or sends a message twice.
