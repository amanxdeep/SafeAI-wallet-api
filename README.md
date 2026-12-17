# Wallet API

A local wallet service for creating accounts, checking balances, depositing money and transferring funds. Amounts are integer paise. Built with Java 21, Spring Boot 3.5.16 and Spring JDBC, with JUnit Jupiter 5 tests.

## Run

Install Java 21. From the project directory, start the service with the Maven wrapper.

```sh
./mvnw spring-boot:run
```

On Windows PowerShell use `.\mvnw.cmd spring-boot:run`. The API listens at `http://127.0.0.1:8080`.

Run tests with `./mvnw test` or `.\mvnw.cmd test` on Windows.

## Try it

In a Unix shell, create two accounts, deposit into the first, then transfer to the second.

```sh
curl -i -X POST http://127.0.0.1:8080/accounts
curl -i -X POST http://127.0.0.1:8080/accounts
curl -i -X POST http://127.0.0.1:8080/accounts/1/deposits \
  -H 'Content-Type: application/json' -d '{"amountPaise":10000}'
curl -i -X POST http://127.0.0.1:8080/transfers \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: transfer-001' \
  -d '{"fromAccountId":1,"toAccountId":2,"amountPaise":2500}'
curl -i http://127.0.0.1:8080/accounts/2/balance
```

The example assumes fresh IDs 1 and 2. On later runs, substitute the IDs returned by account creation and use a new key for a new transfer. After replaying the keyed transfer, the balances remain 7500 and 2500 paise.

## API

| Method | Path | Request | Success |
| --- | --- | --- | --- |
| POST | `/accounts` | Empty body | 201 `{"accountId":1,"balancePaise":0}` |
| GET | `/accounts/{id}/balance` | None | 200 `{"accountId":1,"balancePaise":0}` |
| POST | `/accounts/{id}/deposits` | `{"amountPaise":10000}` | 204 |
| POST | `/transfers` | `{"fromAccountId":1,"toAccountId":2,"amountPaise":2500}` | 204 |

Deposits and transfers accept an optional `Idempotency-Key` header. Account creation does not. Keys are globally unique, nonblank and 1–128 characters long. The successful 204 result, request signature and key are saved in the same transaction. Repeating the same request replays the result. A different operation or parameters with the same key returns 409. Failed requests leave the key reusable.

Missing, null, zero, negative, fractional or string amounts and self-transfers return 400. Duplicate JSON fields and trailing content are rejected. Missing accounts return 404. Insufficient funds and balance overflow return 409. Errors include a message such as `{"error":"Insufficient funds"}`.

## Storage and concurrency

H2 persists data in `./data/wallet.mv.db` for one service process. Spring JDBC transactions lock account rows in increasing ID order to prevent conflicting updates and reduce deadlocks. A database CHECK constraint protects against negative balances.

JUnit tests cover successful and refused transfers, overflow rollback, strict input validation and idempotent retries. A concurrency test runs 800 transfers across 8 threads. The restart test uses a temporary file-backed database. Other tests use in-memory H2.

To verify persistence, restart the service, repeat the balance curl and resend the exact keyed transfer above. The balance should remain unchanged.

## Scope

The local demo excludes authentication, user profiles, multiple currencies and live deployment. The next change would be an auditable ledger recording each debit and credit alongside balance updates.
