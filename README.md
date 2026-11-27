# TMS Compliance Adapter — Quarkus Starter

A working skeleton of the **adapter pattern** for routing e-invoice compliance
calls between **Portugal (AT / Fiskaly)** and **Angola (AGT)** from a single
Quarkus TMS Core. **The Angola side is aligned to the real AGT DS.120 spec
(v1.1, Nov 2025); see `AGT-spec-gap-analysis.md` for the full mapping.**

## Why this exists

The TMS Core must issue fiscally valid invoices in two countries whose rules are
~70% similar but differ in the parts that hurt:

| Concern | Portugal (AT via Fiskaly) | Angola (AGT, per DS.120) |
|---|---|---|
| Protocol | REST/JSON | **Dual: SOAP + REST/JSON** via Oracle Service Bus |
| Auth | Bearer token (24h, refreshable) | **HTTP Basic** (Username/Password headers, OWSM) |
| Signing | RSA hash chain (server-side at Fiskaly) | **Two JWS RS256 signatures** per `registarFactura`: software-info signature + per-document signature; plus a request-level signature on `obterEstado`/`solicitarSerie`/`validarDocumento` |
| Submission model | Synchronous — ACCEPTED immediately | **Synchronous receipt + deferred validation**: `registarFactura` returns `requestID` immediately; validation result comes from polling `obterEstado` |
| Batch | One invoice per call | **Up to 30 invoices per `registarFactura` call** (`numberOfEntries` must match `documents[]` length — error E04) |
| Validation artefact | base64 PNG QR code inline | **`reportUrl`** via `consultarFactura` (no base64 QR in the spec — the printed QR is generated client-side from validated data) |
| Status vocab | ACCEPTED / REJECTED | `resultCode` 0/1/2/7/8/9 + per-document `documentStatus` V/I; `validarDocumento` returns S_A/S_C/S_I/S_RG/S_RJ/S_V |
| Reference | ATCUD | AGT `requestID` (receipt) → `invoiceNo` (validated doc) |
| Mandatory on every request | — | `softwareInfo` (productId, productVersion, softwareValidationNumber, jwsSoftwareSignature) — error E07 without it |
| Idempotency | Fiskaly id | `submissionUUID` (UUID v4, unique per emitter) |

Baking any of this into the Core would force two builds, two release trains,
and a Core that knows about countries it shouldn't. The adapter pattern keeps
the Core clean: **one interface, two implementations, runtime dispatch by
country.**

## Module map

```
tech.maola.invoicing
├── domain                     # Country-agnostic DTOs
│   ├── CountryCode            # The discriminator (PT | AO)
│   ├── Invoice                # What the Core produces
│   ├── Series                 # Document series (incl. AGT authorizedQuantity/first/last)
│   ├── SubmissionResult       # What the Core gets back (artefacts map: qrCodeBase64Png | reportUrl)
│   ├── DocumentType           # FT / FR / NC / ND / ... (AGT §4.1.6 controlled vocab)
│   ├── TaxType                # IVA / IS / IEC / NS
│   └── TaxCode                # NOR / INT / RED / ISE / OUT
│
├── spi                        # The Target (port) + shared qualifier
│   ├── InvoiceComplianceAdapter   # THE interface the Core depends on
│   ├── CountryQualifier           # CDI qualifier tagging adapters by country
│   └── ComplianceException
│
├── adapter
│   ├── portugal
│   │   ├── PortugalComplianceAdapter   # Adapter #1 (wraps FiskalyClient)
│   │   └── client
│   │       ├── FiskalyClient          # Adaptee interface
│   │       └── InMemoryFiskalyClient  # Fake for dev/tests
│   │
│   └── angola
│       ├── AngolaComplianceAdapter     # Adapter #2 (wraps AgtClient, 7 endpoints)
│       ├── AgtCredentialProducer       # CDI producer for software + emitter credentials
│       ├── SoftwareCredentialProvider  # Vendor-level: productId/version/validationNumber + key
│       ├── EmitterCredentialProvider   # Per-tenant: NIF + Basic Auth + private key
│       └── client
│           ├── AgtClient               # Adaptee interface (7 services: registarFactura,
│           └── InMemoryAgtClient       # Fake for dev/tests
│
├── selector
│   └── ComplianceSelector         # Runtime dispatch: country -> adapter
│
├── facade
│   └── ComplianceFacade           # The ONLY class the TMS Core injects
│
└── bootstrap
    └── DemoResource               # GET /demo/issue?country=PT|AO
```

## The pattern, in plain English

```
            +------------------------+
            |   Quarkus TMS Core     |
            |  (orders, dispatch…)   |
            +-----------+------------+
                        |
                        | injects
                        v
            +------------------------+
            |   ComplianceFacade     |   ← single entry point
            +-----------+------------+
                        |
                        | dispatches by CountryCode
                        v
            +------------------------+
            |  ComplianceSelector    |   ← registry of adapters
            +-----+-------------+----+
                  |             |
        +---------+             +-----------+
        |                                   |
        v                                   v
+-------------------+              +-------------------+
| PortugalAdapter   |              | AngolaAdapter     |   ← Adapters
|  (Adapter #1)     |              |  (Adapter #2)     |     implement
+---------+---------+              +---------+---------+     InvoiceComplianceAdapter
          |                                  |
          | delegates                         | delegates
          v                                  v
+-------------------+              +-------------------+
| FiskalyClient     |              | AgtClient         |   ← Adaptees
| (Fiskaly REST)    |              | (AGT REST)        |     (country-specific)
+---------+---------+              +---------+---------+
          |                                  |
          v                                  v
+-------------------+              +-------------------+
| AT / Fiskaly      |              | AGT Angola        |   ← Real backends
+-------------------+              +-------------------+
```

| GoF role | Class in this project |
|---|---|
| **Target** | `InvoiceComplianceAdapter` (the interface) |
| **Adapter** | `PortugalComplianceAdapter`, `AngolaComplianceAdapter` |
| **Adaptee** | `FiskalyClient`, `AgtClient` (and their in-memory fakes) |
| **Client** | `ComplianceFacade` (which the TMS Core calls) |
| **Selector** | `ComplianceSelector` (runtime dispatch by country) |

## Key design decisions

### 1. The Core depends on one interface, never on a country class
`InvoiceComplianceAdapter` is the only SPI the TMS Core imports. Adding
Mozambique (MZ) later = one new class + one new `@CountryQualifier(CountryCode.MZ)`.
The Core and the existing adapters don't change.

### 2. Country is an enum, not a String
`CountryCode` is a closed enum. A typo at the call site is a compile error, not
a runtime `NO_ADAPTER_FOR_COUNTRY`. Never widen to String — the moment you do,
every consumer has to handle every possible value defensively.

### 3. The interface is async-friendly by default
`submit` returns `SubmissionResult`, whose `Status` can be `ACCEPTED`,
`PENDING`, `REJECTED`, or `CANCELLED`. Fiskaly (synchronous) always returns `ACCEPTED`;
AGT (asynchronous) returns `PENDING` and the caller polls via `queryStatus`.
Same interface, two real-world behaviors. This is the single most important
abstraction in the file — without it, AGT's polling would leak into the Core.

### 4. QR retrieval is split out
`fetchQrCode(authorityReference)` is a separate method because AGT returns a
report URL only after `obterEstado` reports a final valid document, while
Fiskaly returns the QR inline. The Core calls `fetchQrCode` only when `submit`
or `queryStatus` returned no QR.
One method, two execution paths, same return type (`Optional<String>`).

### 5. Adapters absorb all country-specific complexity
- **Signing**: JWS RS256 (Angola) lives inside `AngolaComplianceAdapter`.
  Hash-chain signing (Portugal, if going direct to AT) would live inside
  `PortugalComplianceAdapter`. The Core never sees a private key.
- **Auth**: Fiskaly's Bearer-token refresh is internal to `FiskalyClient`.
  AGT's HTTP Basic is internal to `AgtClient`. The interface has no auth concept.
- **Response mapping**: AGT `resultCode` values 0, 1, 2, 7, 8 and 9, and
  per-document `V` or `I`, become `SubmissionResult.Status` values inside the
  Angola adapter. Fiskaly's `state: "ACCEPTED"` becomes the same enum inside
  the Portugal adapter.

### 6. Routing is a CDI selector, not direct `@Qualifier` injection
`@CountryQualifier(CountryCode.PT)` tags the bean, but the actual dispatch goes
through `ComplianceSelector.forCountry(country)`. This lets the country come
from the per-request tenant context (JWT claim, NIF lookup) instead of being
fixed at the injection point — essential for a multi-tenant SaaS.

### 7. The selector fails fast at startup
If two adapters register for the same country (copy-paste bug), the selector
throws at construction time and Quarkus fails to start. Better than a runtime
`ConcurrentModificationException` in production.

### 8. In-memory fakes match each backend's behavior shape
`InMemoryFiskalyClient` returns ACCEPTED synchronously.
`InMemoryAgtClient` returns result code 8 on the first poll and result code 0 on the second.
Tests of the adapters therefore exercise the real async lifecycle, not a
sanitized synchronous shortcut.

## How to extend

### Add a third country (e.g. Mozambique)

1. Add `MZ` to `CountryCode`.
2. Create `adapter/mozambique/MozambiqueComplianceAdapter` implementing
   `InvoiceComplianceAdapter`, annotated `@CountryQualifier(CountryCode.MZ)`.
3. Create `adapter/mozambique/client/MozambiqueClient` (the Adaptee) and an
   in-memory fake.
4. Done. The Core, the facade, the selector, and the other adapters don't change.

### Add cross-cutting concerns (retry, idempotency, metrics)

Don't bake them into the adapters. Wrap `ComplianceFacade` with a CDI
decorator:

```java
@Decorator
@Priority(Interceptor.Priority.APPLICATION)
public abstract class RetryingComplianceDecorator implements ComplianceFacade {
    @Delegate @Any abstract ComplianceFacade delegate();
    // override submit() to retry on transient errors with idempotency key
}
```

The adapters stay single-responsibility; the decorator handles concerns that
apply to all countries identically.

### Go from in-memory fakes to real HTTP clients

1. Annotate `FiskalyClient` and `AgtClient` with `@RegisterRestClient` and
   `@ApplicationScoped`.
2. Move `InMemoryFiskalyClient` and `InMemoryAgtClient` to
   `src/test/java` (or guard with `@IfBuildProfile("dev")`).
3. Configure `quarkus.rest-client."FiskalyClient".url=...` in
   `application.properties`.
4. Uncomment the `rest-client` dependency in `pom.xml`.

### Add per-tenant credentials

The skeleton uses flat config properties (`tms.compliance.pt.fiskaly.api-key`)
because it is single-tenant. For multi-tenant:

1. Replace `@ConfigProperty` injection in the adaptee clients with a
   `TenantCredentialsProvider` that looks up credentials by NIF.
2. The adapter passes the operator's NIF (from the request context) to the
   client on every call.
3. The client constructs the right Basic Auth header or Bearer token per call.

## Running the demo

```bash
cd /home/z/my-project/scripts/tms-compliance-adapter
mvn quarkus:dev
```

Then:

```bash
# Portugal — synchronous, returns ACCEPTED immediately with QR
curl 'http://localhost:8080/demo/issue?country=PT'

# Angola — asynchronous, returns PENDING; poll queryStatus to reach ACCEPTED
curl 'http://localhost:8080/demo/issue?country=AO'
```

## AGT exemption tables

The files under `src/main/resources/agt/` are annexes 9.1 (IVA), 9.2 (IS) and 9.3 (IEC) of DS.120 v1.1, 6 November 2025. Replace them when AGT publishes a new version of those tables.

## What is intentionally NOT here

- **No real HTTP clients to Fiskaly/AGT.** `FiskalyClient` and `AgtClient` are
  in-memory fakes so the pattern compiles, runs and is testable end-to-end
  without external services. Real `@RegisterRestClient` interfaces are a
  drop-in replacement (same method signatures).
- **JWS signing IS implemented** (nimbus-jose-jwt, `JwsSigner`). It uses a real
  RSA key when one is supplied by `SoftwareCredentialProvider` /
  `EmitterCredentialProvider`, and falls back to a deterministic stub when no
  key is configured (the skeleton default) so the project runs without a
  keystore. Wire real keys from a secret manager in production.
- **No SAF-T exporters.** SAF-T (PT) and SAF-T (AO) are separate concerns
  (monthly file submission, not per-invoice). They belong in a sibling
  `SaftExporter` SPI with the same country-adapter shape — out of scope here.
- **No persistence.** The skeleton uses in-memory maps. Production adds a
  `SubmissionRecord` Panache entity keyed by `(tenantNif, invoiceId)` to track
  the `authorityReference` and last-known status across polls and webhooks.
- **PT payment rail not implemented.** The AO Multicaixa rail ships; PT (MB
  WAY / SIBS multibanco) is a sibling `SibsClient` under the same
  `PaymentService` boundary — a pure addition when needed.

## TMS Core + Payment (beyond fiscal compliance)

The skeleton also ships a minimal TMS Core that consumes the compliance facade,
so the whole seam is visible in one repo:

```
tech.maola.invoicing.core
├── order/Order             # transport order (country-tagged)
├── fleet/Vehicle           # a vehicle, available/reserved
├── dispatch/
│   ├── Trip                # one order + one vehicle, ASSIGNED→COMPLETED
│   └── DispatchService     # assigns vehicles, completes trips
├── billing/
│   └── BillingService      # Trip(COMPLETED) → Invoice → ComplianceFacade.submit
│                           # applies per-country IVA (PT 23%, AO 14%)
└── payment/
    ├── MulticaixaClient    # AO payment rail (Express + card-present)
    ├── InMemoryMulticaixaClient
    └── PaymentService      # country-agnostic facade over payment rails
```

End-to-end flow:

```
Order(NEW) ──dispatch──► Trip(ASSIGNED) ──complete──► Trip(COMPLETED)
                                                          │
                                  PaymentService.collect  │  BillingService.invoiceTrip
                                            ▼             ▼
                                  Multicaixa/SIBS    ComplianceFacade.submit
                                                          │
                                          PT: ACCEPTED + QR   AO: PENDING → poll → ACCEPTED + reportUrl
```

## Tests

Plain JUnit 5 + AssertJ — no Quarkus container needed. Each test builds the
adapters by hand with in-memory clients and (for AO) a real generated RSA key
pair, so the JWS path is exercised with nimbus-jose-jwt, not just the stub.

```
src/test/java/com/tms/
├── compliance/adapter/angola/AngolaComplianceAdapterTest.java
│     • AO lifecycle: submit→PENDING, poll→PENDING(8), poll→ACCEPTED(0)+reportUrl
│     • batch: 3 invoices share one requestID; 31 rejected; empty rejected
│     • totals reconciliation rejects non-matching invoices
│     • series registration returns AGT authorized range
│     • JwsSigner: real signing, determinism, insertion-order independence, stub fallback
├── compliance/adapter/portugal/PortugalComplianceAdapterTest.java
│     • PT synchronous: submit→ACCEPTED+QR immediately
│     • queryStatus returns cached ACCEPTED; fetchQrCode returns the PNG
│     • batch loops per-invoice (Fiskaly doesn't batch)
├── core/payment/MulticaixaClientTest.java
│     • card-present approves immediately; Express PENDING→APPROVED on 2nd poll
│     • refund flips to REFUNDED; PT rail throws UnsupportedOperationException
└── core/billing/BillingIntegrationTest.java
      • full AO flow: order→dispatch→complete→invoice→poll→poll→ACCEPTED+reportUrl
      • full PT flow: order→dispatch→complete→invoice→ACCEPTED+QR
      • dispatch fails when no vehicle; cannot invoice a non-completed trip
```

Run with `mvn test`.

## Files

All sources are under
`/home/z/my-project/scripts/tms-compliance-adapter/src/main/java/com/tms/compliance/`.
