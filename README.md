# Event Ledger

A two-service system for ingesting financial transaction events that may arrive **out of order**
and **more than once**, with distributed tracing, resiliency, and observability built in.

## Architecture

```
Client ──POST/GET──▶ Event Gateway (8080) ──REST──▶ Account Service (8081)
                       │  H2 (gatewaydb)              │  H2 (accountdb)
                       └── owns event records ─────────┘  owns balances/transactions
```

- **Event Gateway** (public-facing, port `8080`) is the only entry point for clients. It validates
  input, enforces idempotency on `eventId`, durably stores every event it receives in its own H2
  database *before* calling the Account Service, and forwards the transaction downstream.
- **Account Service** (internal, port `8081`) owns account balances and transaction history in a
  separate H2 database. It is idempotent on `eventId` independently of the Gateway, so even a
  Gateway-side retry can't double-apply a transaction.
- The two services **never share a database or process**. All communication is synchronous REST.

Because the Gateway persists the event locally *before* attempting the downstream call, an event is
never lost even if the Account Service is down — it's just marked `PENDING_DOWNSTREAM` instead of
`APPLIED`, and remains fully queryable via `GET /events/{id}`.

## Out-of-order and idempotency handling

- **Out-of-order**: both services key correctness off `eventTimestamp`, not arrival order. The
  Gateway's `GET /events?account=` sorts by `eventTimestamp` ascending; the Account Service's
  balance is a pure sum over all `CREDIT`/`DEBIT` amounts for the account, so arrival order never
  affects the resulting balance.
- **Duplicate delivery**: `eventId` is the idempotency key at **both** layers — a unique DB
  constraint in each service's schema. Resubmitting a known `eventId` is a no-op: the original
  record is returned with `duplicate: true` and no downstream call/balance mutation happens twice.

## Resiliency pattern: Circuit Breaker

I chose a **circuit breaker** (via [Resilience4j](https://resilience4j.readme.io/)) over pure
retry-with-backoff or a bulkhead:

- The Gateway → Account Service call sits on the client's synchronous critical path. Once the
  Account Service is clearly down, retrying just adds latency and load without helping — failing
  fast is the better user experience and protects the Account Service from being hammered while
  it's trying to recover.
- It's the most deterministic pattern to test: force N failures, assert the breaker opens, assert
  the next call short-circuits without even hitting the network (see
  `ResiliencyAndTracingTest#repeatedFailuresOpenCircuitBreakerAndSubsequentCallsFailFastWithoutHittingAccountService`).
- Configuration (`event-gateway/src/main/resources/application.yml`): sliding window of 10 calls,
  minimum 5 calls before evaluating, opens at ≥50% failure rate, stays open 10s, then allows 3
  trial calls in half-open state.

Timeouts (1s connect / 2s read) are also applied on every downstream call so a slow — not just
down — Account Service can't hang the Gateway indefinitely; a timeout counts as a failure toward
the circuit breaker.

## Distributed tracing

Both services use a servlet filter (`TraceIdFilter`) that:
1. Reads `X-Trace-Id` from the incoming request, generating a UUID if absent.
2. Puts it on the SLF4J `MDC`, so it appears on every structured log line for that request.
3. Echoes it back as a response header.

The Gateway's `AccountServiceClient` reads the trace ID back off the MDC and forwards it as
`X-Trace-Id` on the call to the Account Service, so a single client request is traceable across
both services' logs by grepping for one ID. See
`ResiliencyAndTracingTest#traceIdPropagatesFromGatewayToAccountServiceAndBackToClient`.

*(OpenTelemetry SDK/Collector wiring was intentionally left out to stay inside the time box — the
manual MDC + header approach satisfies the stated minimum bar of "generate, propagate, log". Wiring
in `micrometer-tracing-bridge-otel` + an OTLP exporter would be the natural next step.)*

## Observability

- **Structured logs**: JSON via `logstash-logback-encoder`, including `timestamp`, `level`,
  `message`, `logger`, `service`, and `traceId` (when present).
- **Health checks**: `GET /health` on both services (Spring Actuator, remapped to the bare path),
  including H2 datasource connectivity.
- **Metrics**: Micrometer counters — `event_gateway.events.{received,duplicate,applied,
  downstream_unavailable}` on the Gateway, `account_service.transactions.{applied,duplicate}` on
  the Account Service — plus the Resilience4j circuit breaker's own health indicator, all exposed
  at `GET /metrics` and `GET /prometheus`.

## Graceful degradation when Account Service is down

| Endpoint | Behavior with Account Service down |
|---|---|
| `POST /events` | Event is still persisted locally; returns `503` (not `500`, doesn't hang) |
| `GET /events/{id}` | Still works — Gateway-local data only |
| `GET /events?account=` | Still works — Gateway-local data only |
| `GET /accounts/{id}/balance` (Gateway passthrough) | Returns `503` with a clear message |

## Running it

### Docker Compose (preferred)

```bash
docker-compose up --build
```

Gateway on `http://localhost:8080`, Account Service on `http://localhost:8081`. Compose waits for
each service's `/health` to report healthy before starting the next.

Then, optionally, run the end-to-end smoke test against the real running services:

```bash
./smoke-test.sh
```

### Manual (no Docker)

Requires JDK 17+ and Maven 3.9+.

```bash
# terminal 1
cd account-service && mvn spring-boot:run

# terminal 2
cd event-gateway && mvn spring-boot:run
```

## Running the tests

```bash
cd account-service && mvn test
cd event-gateway && mvn test
```

- `account-service`: unit tests for balance computation, idempotency, and out-of-order arrival;
  an `@AutoConfigureMockMvc` integration test for the HTTP layer.
- `event-gateway`: `EventControllerTest` covers core functionality (validation, idempotency,
  chronological ordering) against a WireMock stand-in for the Account Service.
  `ResiliencyAndTracingTest` covers trace propagation, circuit breaker opening under repeated
  failure, and graceful degradation of read endpoints when the Account Service is down — this is
  the "full Gateway → Account Service flow over real HTTP" integration test (WireMock is used as
  a controllable stand-in for Account Service's HTTP interface rather than standing up a second
  Spring context, but every call is a real HTTP round trip).

## API summary

**Event Gateway** (`:8080`)
| Method | Path | |
|---|---|---|
| POST | `/events` | Submit an event. `201` new + applied, `200` duplicate, `503` if Account Service is unreachable/circuit open (event still saved locally) |
| GET | `/events/{id}` | Fetch one event |
| GET | `/events?account={id}` | List an account's events, chronological by `eventTimestamp` |
| GET | `/accounts/{id}/balance` | Passthrough balance query (added beyond the base spec to exercise graceful degradation end-to-end) |
| GET | `/health` | Health check |

**Account Service** (`:8081`)
| Method | Path | |
|---|---|---|
| POST | `/accounts/{id}/transactions` | Apply a transaction, idempotent on `eventId` |
| GET | `/accounts/{id}/balance` | Current balance |
| GET | `/accounts/{id}` | Account detail + recent transactions |
| GET | `/health` | Health check |

## Known simplifications (given the time box)

- No auth/authz — out of scope per the brief.
- `ddl-auto: update` for H2 rather than a migration tool (Flyway/Liquibase) — fine for an
  in-memory DB that resets every run.
- No async fallback/queueing when the Account Service is down (listed as a bonus) — events are
  preserved but not auto-replayed once the Account Service recovers; that would be the natural
  next feature.
