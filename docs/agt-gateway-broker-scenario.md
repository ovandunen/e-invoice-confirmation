# AGT Gateway: broker-based scenario (draft, 2026-11-30)

Status: scenario draft for a separate long-term project. Nothing here was tested against the AGT sandbox. Facts about AGT come from `agt-spec-validation.md` (DS.120 v1.1). Figures marked (estimate) are assumptions, not measurements.

## 1. Why a separate gateway

AGT is the one external system every invoice must pass, and it has limits we do not control and partly do not know:

- `registarFactura` accepts up to 30 documents per call and returns only a `requestID`; the result comes later through `obterEstado` (4.1.2, 4.1.7, 4.2.7).
- Rate limits are undocumented. E98 (HTTP 429) exists for repeated requests; the "100 calls per day" figure is an estimate, not a limit (finding 16).
- A timeout on `registarFactura` leaves no `requestID`, and the spec gives no recovery path (finding 5). A document already registered is rejected with E09, so blind resends are unsafe (finding 4).
- Series must be requested (`solicitarSerie`) and numbered locally inside the authorised range, without gaps (finding 11).
- Every request needs a software signature, every document its own signature (4.1.6).

So the rule for the whole company group is: no application talks to AGT directly. Every request goes through one gateway whose core is a durable message broker. Chama, Oportunidade, Odoo and future products become producers. The gateway is its own product, with its own repository, release cycle and certification.

## 2. Goals and non-goals

Goals
- Never lose an invoice, never submit one twice, never exceed AGT's tolerance.
- Absorb bursts and AGT outages by buffering; deliver results back asynchronously.
- Multi-taxpayer from day one (each company has its own NIF, credentials, series, quota).
- Full audit trail of every request, response and state change.

Non-goals (for now)
- Issuing the accounting entries (stays in Odoo or the producing system).
- Rendering PDFs or sending e-mail (consumers of the result event do that).
- Buyer-side services `validarDocumento` and `listarFacturas` (finding 14).

## 3. Architecture

```mermaid
flowchart LR
    subgraph Producers
        C[Chama backend]
        O[Oportunidade]
        X[Odoo module]
    end
    subgraph Gateway
        API[Ingest API<br/>idempotency key]
        T1[(submit.requested)]
        V[Validator]
        N[Series and numbering]
        B[Batcher]
        S[Signer]
        L[Rate limiter<br/>and circuit breaker]
        SE[Sender]
        T2[(status.poll)]
        P[Poller]
        T3[(result)]
        D[(dead letter)]
        DB[(State store<br/>Postgres)]
        K[Key vault]
    end
    AGT[AGT API]
    API --> T1 --> V --> N --> B --> S --> L --> SE --> AGT
    SE --> T2 --> P --> AGT
    P --> T3
    V --> D
    SE --> D
    S -.-> K
    API -.-> DB
    SE -.-> DB
    P -.-> DB
    T3 --> C
    T3 --> O
    T3 --> X
```

Components

| Component | Job |
|---|---|
| Ingest API | Accepts a document (REST). Requires an idempotency key (producer id + document id). Writes to the state store and the broker in one transaction (outbox) and returns a gateway id immediately. |
| Broker | Durable, replayable log. Partition key = taxpayer NIF + series code, which gives ordering per series and one in flight per series. A Kafka-compatible broker fits here (see section 8). |
| Validator | Local pre-checks from finding 12 (E21, E16, E17, E19, E13, E12, E26, E27, E29, exemption codes) and the rounding rule (finding 10). Failures never reach AGT. |
| Series and numbering | Calls `solicitarSerie` and `listarSeries`, hands out document numbers inside the authorised range, requests a new range before it runs out (also next-year series after 15 Dec). One owner per series. |
| Batcher | Groups documents of the same taxpayer and series into one `registarFactura` call, at most 30 (configurable, finding 13). Flushes on size or on a time window. |
| Signer | Builds the JWS signatures with the taxpayer's or software key from the vault. Blocked until AGT tells us the signing payload format (finding 7). |
| Rate limiter and circuit breaker | Token bucket per taxpayer and one global bucket. On E98, 429 or timeouts it slows down adaptively and opens the circuit when AGT is down. |
| Sender | Performs the call, stores the `requestID`, publishes a poll task. |
| Poller | Calls `obterEstado` with the `requestID`, maps `resultCode` (0/1/2/7/8/9) and per-document `V` or `I`. Poll delay grows with backoff; code 7 (not yet processed) waits and retries. |
| Result topic | Publishes `document.validated` or `document.rejected` with error codes. Consumers decide what to do (post in Odoo, render, send, notify). |
| Dead letter and reconciler | Holds anything that cannot be decided automatically, in particular lost responses. |
| State store | Source of truth for the state machine below, the audit log and the quotas. |

## 4. Document state machine

RECEIVED, LOCAL_INVALID (terminal, back to producer), NUMBERED, BATCHED, SIGNED, SENT_UNKNOWN (call made, no answer yet), SUBMITTED (has `requestID`), VALIDATED (V, terminal), REJECTED (I, terminal), NEEDS_RECONCILIATION.

Rules
- A document never moves backwards except SENT_UNKNOWN to NEEDS_RECONCILIATION.
- Only the Sender may create SENT_UNKNOWN, and it writes that state before the call, so a crash cannot lose it.
- Terminal states are never resubmitted. A rejected document is corrected by a new document (status C with `rejectedDocumentNo`, finding 9), which gets a new number.

## 5. Scenarios

### 5.1 Normal flow

```mermaid
sequenceDiagram
    autonumber
    participant P as Producer
    participant G as Gateway API
    participant Q as Broker
    participant W as Workers
    participant A as AGT API
    participant R as Consumers
    P->>G: submit document, idempotency key
    G->>Q: outbox, submit.requested
    G-->>P: gateway id, status RECEIVED
    Q->>W: validate, number, batch, sign
    W->>A: registarFactura, up to 30 documents
    A-->>W: requestID
    W->>Q: status.poll with requestID
    loop until final
        W->>A: obterEstado with requestID
        A-->>W: resultCode, V or I per document
    end
    W->>Q: result event
    Q->>R: validated or rejected
```

### 5.2 Peak and burst
Demand arrives faster than AGT is allowed to take it (for example the evening peak). The broker absorbs it, the limiter paces the Senders, and the producer only sees longer time to validation. Back-pressure signal: if backlog age passes a threshold, the API still accepts but reports an estimated delay.

### 5.3 AGT answers 429 or E98
The limiter halves the send rate for that taxpayer (AIMD: halve on error, add slowly on success), the batch goes back with delay, and an alert fires if it repeats. No duplicate send, because the batch was never marked as submitted.

### 5.4 AGT is down
The circuit opens. Documents keep queueing and stay in NUMBERED or BATCHED. A probe call closes the circuit when AGT returns. Open question: what is the legal limit for issuing without confirmation? The spec defines a contingency indicator for series but not the transmission deadline (section 3 of the validation doc). Do not let producers hand the passenger a final invoice before this is answered.

### 5.5 Lost response (timeout after sending)
Hardest case. State SENT_UNKNOWN, no `requestID`. Never resend blindly (E09 risk, finding 4). The reconciler asks AGT whether the documents exist (candidates: `consultarFactura`, `listarSeries`), and if it cannot decide it moves them to NEEDS_RECONCILIATION for a person. Design depends on what the sandbox shows (finding 5), so this is a Phase 0 spike.

### 5.6 Rejected document
Result event carries error codes. The producing system, not the gateway, decides to issue a correction. The gateway offers an endpoint that submits the corrective document with the reference.

### 5.7 Producer sends the same document twice
The idempotency key returns the original gateway id and current state. No second number is consumed.

## 6. Capacity example (estimate)

Using 112,000 passengers a day for Chama alone:
- 112,000 / 30 = about 3,700 submit calls a day if every batch is full. With a 5 to 10 second flush window and an average of 1.3 documents a second, batches hold about 6 to 13 documents, so roughly 7,000 to 15,000 submit calls a day.
- Polling adds about the same number again.
- Even the high end is about 0.3 calls a second on average. The real constraint is AGT's unknown limits and the burst factor, not our hardware.
- Latency trade-off: a longer flush window means fewer calls but later confirmation. Make the window a per-taxpayer setting.

The 50,000-company ambition multiplies this by the number of active taxpayers. At that point the per-taxpayer and global limiters and fair scheduling matter more than raw throughput.

## 7. Cross-cutting concerns

- Security: per-taxpayer credentials and signing keys in a vault or HSM, never in topics or logs. The gateway is the only holder of AGT credentials. Network egress to AGT from the gateway only.
- Multi-tenancy: quotas, topic ACLs and metrics per taxpayer. A noisy taxpayer must not starve others.
- Observability: time-to-validation per taxpayer, backlog age, E98 rate, circuit state, NEEDS_RECONCILIATION count, rejected rate by error code.
- Audit and retention: keep request, response and signature artifacts for as long as AGT or the law requires (not verified here).
- Environments: sandbox host `sifphml.minfin.gov.ao` for tests, production URL only as configuration obtained from AGT (finding 2).
- Certification: AGT software certification covers the gateway, so keep its change process disciplined.

## 8. Technology options

| Option | Fits when | Watch out for |
|---|---|---|
| Kafka or a Kafka-compatible broker (Redpanda) | Many taxpayers, per-key ordering, replay for audit and bug fixes, several consumers | Operations cost; Kafka has no per-message delay, so retries and poll delays need retry topics or a scheduler table |
| RabbitMQ | Simple work queues, delayed retries by plugin or TTL queues | Ordering per series needs single-consumer queues per key, replay is weaker |
| Postgres outbox with workers | First version, one or few taxpayers | Becomes the limit at high volume; keep the interfaces so it can be swapped |
| Cloud queue (SQS and similar) | You want no broker operations | FIFO queue limits, vendor lock-in, replay is limited |

Suggested: start behind a small interface (publish, consume, delay) so the first version can run on the Postgres outbox and move to Kafka when the second or third taxpayer arrives. Decide before Phase 2.

## 9. Relation to existing work

- `quarkus-agt-fe` becomes the protocol client inside Sender, Poller, Signer and Validator (DS.120 types, JWS, services).
- The earlier decision to put per-taxpayer throttling and one-in-flight-per-series inside the library moves to the gateway, because the library cannot see other instances. The library keeps a minimal, configurable client-side guard only. Record this change in the decisions note.
- Odoo stops calling AGT. It consumes `document.validated` and `document.rejected` events and keeps the gate: no posting or sending before validated.
- Chama stops carrying AGT logic in the backend.

## 10. Phases

0. Sandbox spike (2 to 4 weeks, estimate): signing payload, rate limits, lost-response behaviour, batch limit, series behaviour, E98 timing. Output: a short facts document that replaces the open questions below.
1. Single-tenant MVP on the Postgres outbox: ingest, validate, number, batch, sign, send, poll, result events, dead letter, metrics.
2. Multi-tenant: vault, quotas, fair scheduling, per-taxpayer limiter, broker swap if needed.
3. Hardening and certification: reconciliation tooling, chaos tests for AGT outage and lost responses, load tests at the 112,000-a-day figure and beyond, audit exports.
4. Product: onboarding for new taxpayers, admin console, pricing, support process.

## 11. Open questions (ask AGT or test in the sandbox)

1. JWS payload format for request and document signatures (blocking).
2. Real rate limits per taxpayer and per software; minimum wait for `resultCode` 7.
3. Recovery path after a lost `registarFactura` response.
4. Contingency rules: deadline and what may be given to the customer meanwhile.
5. Whether one software certificate may serve many taxpayers through one gateway, and who holds the signing keys.
6. Batch size above 30: error or silent cut-off (finding 13).
7. Credit notes and cancellation through the same flow (README lists no service for credit notes).
8. Legal retention period and format for stored requests and responses.
