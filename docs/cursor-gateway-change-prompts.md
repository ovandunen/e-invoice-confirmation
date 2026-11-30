# Prompts for Cursor: adjust the projects to the AGT gateway flow (2026-11-30)

Reason for the change: per-ride passenger invoices no longer go from the backend or Odoo straight to AGT. Every document goes through one AGT gateway (separate project, git repository `e-invoice-gateway`, RabbitMQ first). The gateway numbers, batches, signs, paces and polls. A sender service delivers validated invoices. Odoo books summary entries and handles driver vouchers and subscription invoices. The target flow is the sequence diagram in section 4 of `gap-analysis-and-odoo-invoicing.md`, and the gateway design is in `agt-gateway-broker-scenario.md`.

Repository names (both generic, shared by several projects such as the ride-hailing platform and BMS monitoring):
- `e-invoice-gateway`, remote `git@github.com:ovandunen/e-invoice-gateway.git`: the gateway. It replaces the working name `driver-gateway`. AGT only for now; other countries are not in scope.
- `e-invoice-confirmation`: the AGT e-invoicing library (`quarkus-agt-fe`). It replaces the old repository name `driver-invoice-confirmation`.

How to use: open one repository in Cursor (Agent mode), attach the documents named under "Attach", and paste the shared block plus the prompt for that repository. Each prompt has two steps. Step 1 is read-only and produces an impact report. Stop after step 1 and wait for approval. Step 2 changes code only after the answer.

Commands Cursor can use (adjust if the build tool differs):

```bash
./mvnw -q test
./mvnw -q test -Dtest='*Invoice*,*Agt*,*Gateway*'
grep -rniE "agt|registarFactura|obterEstado|solicitarSerie|listarSeries|quarkus-agt-fe" src/main
grep -rniE "numera|sequence|series|documentNo|invoiceNumber" src/main
grep -rniE "throttl|rateLimit|semaphore|inFlight|backoff|retry" src/main
grep -rniE "odoo|jsonrpc|xmlrpc|json2" src/main
grep -rniE "mail|whatsapp|sms|smtp|push|fcm" src/main
grep -rn "@Path\|@GET\|@POST\|@PUT\|@DELETE" src/main --include=*.java
ls src/main/resources/db/migration 2>/dev/null
```

Attach for every prompt: `agt-gateway-broker-scenario.md`, `gap-analysis-and-odoo-invoicing.md` (section 4), `agt-spec-validation.md`.

---

## Shared block (paste first, in every repository)

You are changing this repository to fit a new invoicing flow. Read the attached documents first. Summary of the target flow:

1. The ride backend confirms payment, then submits the passenger invoice to the AGT gateway (repository `e-invoice-gateway`) with a REST call. The idempotency key is the ride id. The gateway answers 202 with a gateway id and status RECEIVED.
2. The gateway does local checks, then numbers the document from the right series (one writer per series), batches up to 30 documents, signs them, waits for a send slot and calls `registarFactura`. It receives a `requestID`, then polls `obterEstado` with backoff until the result is final (V validated, I rejected per document). It never resends blindly after a lost response.
3. The gateway publishes `document.validated` or `document.rejected` events. Nobody except the gateway talks to AGT, holds AGT credentials, signs documents or creates AGT document numbers.
4. On validated, the backend asks the sender service to deliver the invoice (e-mail, WhatsApp or in-app) and sends a push notification. On rejected, the backend submits a correction as a new document (status C with the rejected document number), which gets a new number.
5. Odoo receives daily summary entries per day, payment method and driver, with the AGT number range. Odoo-created documents (weekly driver vouchers, monthly subscriptions, business customer invoices) are also submitted through the gateway, and Odoo never posts or sends them before they are validated.

Rules for your work:
- Stay on the given task. Add no function that the requirement does not need. Keep the code simple.
- Use a DDD approach, follow SOLID and clean-coding principles, and use ports and adapters where they fit (for example the gateway client and the broker are ports with adapters).
- A class must not exceed 8 methods or 300 lines. Split into a related class instead.
- Add unit tests that prove the known use cases. No business logic in the database.
- Do not make assumptions. If something is unclear or the documents contradict the code, stop and list your questions.
- Comments in zsh or bash scripts must not use the hash sign. Do not install anything remotely and do not git-stash anything without my consent. Password login stays disabled during development.
- Base every statement on code you read. Cite file path and class or method. Say "not found" instead of guessing.
- Known blockers (do not guess them, put the code behind a port and report): the JWS signing payload format, AGT rate limits, recovery after a lost `registarFactura` response, the series plan (FR for immediate ride invoices is an assumption), the document type for driver vouchers, and the accountant's approval of summary entries (OD-03, OD-04).

---

## Prompt A: repository `e-invoice-gateway` (AGT gateway, new project)

Keep this repository generic: no ride, trip, driver or vehicle types anywhere. A document is an invoice with issuer, recipient, lines, tax and totals. The only project-specific value is the idempotency key chosen by the producer. Depend only on the generic invoicing port of the library (`ComplianceFacade.submit(country, invoice)` and `Invoice`) through an adapter, never on the sample package `tech.maola.invoicing.core` (ride sample: `Order`, `Trip`, `BillingService`, `/tms/...`).

Step 1, read-only. If the repository is empty or new, write `gateway-plan.md` instead of an impact report. Plan the following from `agt-gateway-broker-scenario.md` and list questions:
- Modules and packages by domain: ingest, validation, numbering, batching, signing, pacing, submission, polling, result events, reconciliation.
- The ports (broker publish, consume and delay; state store; AGT client; key vault; clock) and their first adapters: RabbitMQ with quorum queues, the `quarkus-agt-fe` library from the `e-invoice-confirmation` repository as the AGT client.
- Document state machine: RECEIVED, LOCAL_INVALID, NUMBERED, BATCHED, SIGNED, SENT_UNKNOWN, SUBMITTED, VALIDATED, REJECTED, NEEDS_RECONCILIATION, with allowed transitions.
- Proposed REST contract: `POST /documents` (idempotency key header, taxpayer NIF, document type, payload) returning 202 with gateway id, `GET /documents/{gatewayId}` for status, and event names `document.validated` and `document.rejected`. Mark the field list as proposed and ask me to confirm it.
- Test plan for each rule below.

Step 2, after my approval, build in small steps, each with unit tests:
1. Ingest API with idempotency: a second submission with the same key returns the same gateway id, number and state, and consumes no new number.
2. Local validator from the validation findings in `agt-spec-validation.md`. A failing document becomes LOCAL_INVALID, goes back to the producer and consumes no number.
3. Numbering: the only place that creates AGT document numbers. One writer per series (one queue per series, or hashing into fixed queues with a single active consumer), number only after the local checks, a retry for the same key reuses the number, every number has a recorded state, a lost-response number is never reused.
4. Batcher: same taxpayer and series, at most 30, flush on size or time window (configurable per taxpayer).
5. Pacing: token bucket per taxpayer plus a global bucket, adaptive slowdown on 429 or E98, circuit breaker on outage with a probe call.
6. Submitter: write SENT_UNKNOWN before the call, store the `requestID`, publish a poll task with a delay.
7. Poller: `obterEstado` with the `requestID`, map `resultCode` and per-document V or I, republish with a longer delay if not final.
8. Result events, dead-letter queue and reconciler skeleton that never resends blindly.
9. Duplicate delivery protection: ignore an invoice id that already has a final state.

Out of scope: PDF rendering, e-mail or WhatsApp sending, accounting entries, other countries (Fiskaly and others), the signing algorithm details until AGT confirms the payload format.

---

## Prompt B: library repository `e-invoice-confirmation` (library `quarkus-agt-fe`)

This repository is shared by several projects (the ride-hailing platform, BMS monitoring and others). Keep it free of anything specific to one project.

Step 1, read-only. Write `library-change-impact.md`:
1. List which of these the library does today, with evidence: numbering or series state, per-taxpayer throttling, one-in-flight-per-series ordering, retries and backoff, polling loops, persistence, any scheduler.
2. Mark each as: stays (protocol knowledge), moves to the gateway, or becomes a small configurable client-side guard.
3. List the public API (services `solicitarSerie`, `listarSeries`, `registarFactura`, `obterEstado`, optionally `consultarFactura`) and check that it can be called from gateway workers: stateless, thread-safe, no hidden global state, errors mapped to AGT codes (E09, E34 to E38, E93, E94, E98).
4. Check batch size handling (at most 30), the request signature and per-document signature hooks (payload format unknown, so they must be a port), and rounding rules.
5. List any reference to the old repository name `driver-invoice-confirmation` (README, build files, group and artifact ids, CI, package names) and any ride-hailing specific code or naming, and propose what to rename.
6. Limits that block non-ride documents, with evidence and the DS.120 rule behind each (or "not verified"): only AOA accepted; credit notes and receipts rejected; every line sent as product `SVC` with unit `UN`. For each, say whether the new flow needs it: corrections as new documents with status C, driver vouchers (document type undecided), service charges from other projects such as BMS monitoring.
7. The sample package `tech.maola.invoicing.core` (ride sample with `Order`, `Trip`, `Vehicle`, `BillingService`, `PaymentService`, `/tms/...`): list what depends on it and propose moving it out of the library, for example to the ride backend or a separate sample module.

Step 2, after approval:
- Remove numbering state and cross-instance throttling from the library, keep only a small configurable client-side guard.
- Keep the library free of queue, broker and database code.
- Keep or add tests for request and response types, error mapping and the local validator.
- Apply the renames from item 5 and the moves from item 7 that I approve, and lift only the limits from item 6 that I approve. Do not change behaviour that is not in the impact report.

---

## Prompt C: ride backend repository

Step 1, read-only. Write `backend-invoice-change-impact.md`:
1. Where the backend uses `quarkus-agt-fe`, creates invoices, invoice numbers or Odoo invoices, with evidence.
2. Where a ride becomes completed and paid (the trigger for invoice submission), and which events the backend already publishes.
3. Whether the ride request and payment code have idempotency keys.
4. The current Odoo integration: what is posted, how, retries, reconciliation.
5. List the changes needed, ordered, each tied to a requirement id (OD-xx, PR-xx).

Step 2, after approval, in small steps with unit tests:
1. Port `InvoiceGateway` with an adapter that calls the `e-invoice-gateway` REST API, idempotency key = ride id, retries on network failure with the same key, and a stored gateway id on the ride.
2. Submit after payment is confirmed and the ride is completed. The backend builds the document data (lines, VAT, customer NIF if given) but never creates a number.
3. Consume `document.validated` and `document.rejected`. On validated: store number and date, ask the sender to deliver, send the push notification. On rejected: store the codes, create the correction document and submit it as a new document with status C and the rejected document number.
4. Remove any direct AGT call, AGT credential and local invoice number generator.
5. Daily summary entry to Odoo per day, payment method and driver, with the AGT number range (behind a port, because OD-03 and OD-04 are open).
6. Authentication towards the gateway as a service (client credentials). Ask me which identity mechanism is ready before you choose.

---

## Prompt D: sender service repository (new, Quarkus)

Step 1, read-only or plan: write `sender-plan.md` with the module layout, ports and questions. Ask me about storage and retry mechanism instead of choosing; do not propose a database for sending e-mails.

Step 2, after approval, build with unit tests:
1. Input: a request to deliver one validated invoice (invoice id, recipient data, preferred channel, document reference). Idempotent by invoice id.
2. Channels as ports with adapters: e-mail, WhatsApp, in-app. Rendering the invoice PDF is out of scope unless I say so.
3. Temporary failure: retry with growing delays. Permanent failure (bounce, invalid number): switch to the next channel. Stop after a configurable number of attempts.
4. Result: report the delivery result back to the caller (backend or Odoo), including channel and attempts.
5. Callers: the backend (rides) and Odoo (vouchers and subscriptions, by webhook plus a regular sweep for missed ones).

---

## Prompt E: Odoo custom module(s) (e-invoice confirmation)

Step 1, read-only. Write `odoo-module-change-impact.md`:
1. Where the module calls AGT directly, signs documents, creates numbers or uses Odoo sequences for AGT documents.
2. Custom fields on the invoice today (external id, AGT request id, status, hash, validation date, error codes, series).
3. Whether posting, sending and printing are gated on AGT validation.
4. How mails are sent today and what happens to failed mails.

Step 2, after approval:
1. Odoo-created documents (weekly driver vouchers, monthly subscriptions, business customer invoices) are submitted to `e-invoice-gateway` with an idempotency key. The document number comes from the gateway and is stored as given. Odoo sequences must not number AGT documents.
2. Fields: gateway id, AGT status (draft, submitted, validated, rejected), error codes, series, number from the gateway.
3. Gate: an Odoo-created document cannot be posted, sent or printed for the client until the status is validated. A rejected document stays draft and shows the error codes.
4. Consume `document.validated` and `document.rejected` through a webhook endpoint plus a scheduled sweep for missed ones. The gateway does the polling, so remove any polling of AGT from Odoo.
5. Sending goes through the sender service, with the result written back to the chatter.
6. Accept the daily summary entries from the backend (per day, payment method, driver, with the AGT number range). Mapping and journal choices follow the accountant's answer (OD-03), so ask me before choosing accounts.

---

## Prompt F: driver and passenger apps (small)

Only the passenger app is affected. Step 1: find how an invoice would be shown (history, receipt screen, push handling) and report. Step 2, after approval: show the invoice entry in the trip history when the push notification says it is available, and nothing else. The driver app needs no change for this flow.

---

## Order of work

1. Settle the open questions (series plan, voucher document type, OD-04, signing payload, rate limits) with the accountant and AGT, or put them behind ports.
2. Prompt B (`e-invoice-confirmation`), because the gateway builds on it.
3. Prompt A (`e-invoice-gateway`), first with a fake AGT client, then against the sandbox host.
4. Prompt C (backend), then D (sender), then E (Odoo), then F.
5. End-to-end test with the sandbox: one ride from payment to validated invoice delivered, plus the failure cases (429, outage, lost response, rejected document).
