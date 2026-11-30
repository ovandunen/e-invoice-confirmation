# Library change impact (`e-invoice-confirmation`)

Step 1 only. No code was changed. Evidence is from this repository. `agt-spec-validation.md` and `gap-analysis-and-odoo-invoicing.md` are not in this repository, so a DS.120 rule that is not also stated in code is marked **not verified**.

The on-disk `agt-gateway-broker-scenario.md` is an earlier draft. This report follows the 2026-11-30 text that includes the client review (SENDING, result code 9, caller-supplied `documentNo`, NIF on every row).

## 1. What the library does today

| Concern | Today | Evidence |
|---|---|---|
| Numbering | Invents a document number. Stores no series counter and no used-number set. | `AgtDocumentBuilder.documentNo` returns `"FT " + year + "/A/" + id.substring(0, 8)`. `Invoice` has no `documentNo` field. `Series` holds `firstDocumentNo` and `lastDocumentNo` as values returned by `solicitarSerie`; nothing in `src/main` advances a sequence inside that range. |
| Series state | One `solicitarSerie` call returns a `Series`. No store, no `listarSeries` on the public facade. | `AgtSeriesService.register` calls `agt.solicitarSerie` and maps `seriesFEResult`. `InvoiceComplianceAdapter` has `registerSeries` only. `listarSeries` exists on `AgtClient` and `HttpAgtClient`. |
| Per-taxpayer throttle | Not found. | No `throttl`, `rateLimit`, token bucket, or semaphore under `src/main`. |
| One in flight per series | Not found. | No in-flight lease, lock, or per-series queue under `src/main`. |
| Retries and backoff | Not found. The client classifies some failures as retryable and stops. | `AgtRetryableException` javadoc says the caller may resend. No retry loop and no delay under `src/main`. `Thread.sleep` appears only in `JdkAgtHttpSenderFailureTest`. |
| Polling loop | Not found. One `obterEstado` per `queryStatus` call. | `AgtStatusService.query` calls `agt.obterEstado` once and returns. `InMemoryAgtClient` counts polls so a test can call `queryStatus` twice; the adapter does not loop. |
| Persistence | Not found. | No datasource, migration directory, or repository under `src/main`. `InMemoryAgtClient` keeps `ConcurrentHashMap`s for tests. |
| Scheduler | Not found. | No `@Scheduled` under `src/main`. |

## 2. Where each concern goes

| Concern | Decision |
|---|---|
| Protocol: REST bodies, JWS, `obterEstado` mapping, batch cap, rounding check, exemption annexes 9.1–9.3 | Stays in the library. |
| Invented `documentNo` | Moves to the gateway. The library must accept the number the gateway passes. |
| Series range ownership, one writer per series, lost-number reservation | Moves to the gateway. `solicitarSerie` and `listarSeries` stay as calls the gateway makes. |
| Durable throttle, circuit breaker, backoff, poll loop | Move to the gateway. |
| Persistence and the document state machine | Move to the gateway. |
| Client-side guard | A small configurable guard can stay: reject a batch larger than `tms.compliance.ao.agt.max-documents` (default 30) in `AgtSubmissionChecks.check`. That guard already exists. No cross-instance throttle exists to remove. |

## 3. Public API the gateway can call

`ComplianceFacade` (`submit`, `submitBatch`, `queryStatus`, `fetchQrCode`, `registerSeries`) is stateless apart from the single CDI emitter. It does not accept a document number, and it does not expose `listarSeries` or `consultarFactura`.

`AgtClient` does expose the services the gateway named:

| Method | On `AgtClient` | On `ComplianceFacade` |
|---|---|---|
| `solicitarSerie` | yes | only as `registerSeries(Series)`, which builds the body itself (`establishmentNumber` is the literal `"1"` in `AgtSeriesService.register`) |
| `listarSeries` | yes | not found |
| `registarFactura` | yes | only as `submit` / `submitBatch`, which build the body and the number |
| `obterEstado` | yes | only as `queryStatus(String)`, which parses `requestID\|documentNo` |
| `consultarFactura` | yes | not as its own method. `AgtStatusService.fetchReportUrl` calls it after a final `obterEstado` |

`HttpAgtClient` and `JdkAgtHttpSender` keep no per-call mutable state. `HttpClient` is safe to share. `InMemoryAgtClient` is a test double with its own maps. There is no hidden production global for series or invoices.

The running CDI graph is single-tenant. `AgtCredentialProducer.produceEmitterCredential` is `@ApplicationScoped` and reads one NIF, username, and password from `application.properties`. The class comment says a per-tenant registry is future work. Gateway workers for several taxpayers cannot share that one bean. They can construct `AngolaComplianceAdapter` or `HttpAgtClient` per NIF; those constructors exist.

Error codes:

| Code | In this library |
|---|---|
| E93, E94, E98 | If the HTTP body has both `idError` and `descriptionError`, `AgtOutcomeClassifier.http` throws `ComplianceException` with that code. Covered by `HttpAgtClientTest`. |
| 429 without that pair | `ComplianceException` with code `"429"`. Not `AgtRetryableException`. |
| E09, E34, E35, E36, E37, E38 | Not found as named checks. A body that carries `idError` would surface as `ComplianceException` with whatever code AGT sent. A 200 body with `errorList` is returned to `AgtRegistarService.submit`, which throws `ComplianceException` with the first `idError`. |
| Local rejects that are not those codes | `AGT_BATCH_TOO_LARGE`, `ISSUER_MISMATCH`, `UNSUPPORTED_DOCUMENT`, `E21`, `TAX_ROUNDING`, `TAX_EXEMPTION_REQUIRED`, `TOTALS_MISMATCH`, `AGT_CREDENTIALS`, `TAX_SCALE`. |

## 4. Batch size, signatures, rounding

Batch. `AngolaComplianceAdapter` passes `30` unless `tms.compliance.ao.agt.max-documents` is set. `AgtSubmissionChecks.check` throws `ComplianceException` `AGT_BATCH_TOO_LARGE` when the list is longer. It does not drop the extra documents. `AgtRegistarService.submit` sets `numberOfEntries` to the list size.

Signatures. Not a port. `AgtSignatures` builds three claim maps and `JwsSigner.sign` serialises them with sorted keys and RS256. A null private key returns `"jws-stub:" + hash` (`JwsSigner.sign`). `JwsSigner` states that DS.120 does not fix a JCS profile. The payload is an assumption inside a `final` class. Gateway signing should keep calling this until AGT confirms the bytes; extracting a port is a separate change.

Rounding. `AgtSubmissionChecks.reconcileTotals` requires `lineTax` to equal `lineNet * rate / 100` rounded with `RoundingMode.UP` to two decimals, or it throws `TAX_ROUNDING`. `AgtMoney.atMostTwoDecimals` refuses a value that needs rounding (`RoundingMode.UNNECESSARY`) with `TAX_SCALE`. The annex text for that rule is **not verified** here; the code comment in `AgtSubmissionChecks` does not cite a finding number.

## 5. Old name and ride-specific naming

`driver-invoice-confirmation`: not found in `pom.xml`, `README.md`, `src`, or CI. CI is not found (no `.github` directory). The string appears only in `cursor-gateway-change-prompts.md`.

Ride and TMS naming that is still in the library:

| Place | Text |
|---|---|
| `pom.xml` | `artifactId` `tms-compliance-adapter`. `groupId` `tech.maola.invoicing`. |
| `README.md` | Title "TMS Compliance Adapter". Paths under `tms-compliance-adapter`. Package examples still say `com.tms` in the "how to run" section; `src` itself has no `com.tms` (not re-grepped line by line beyond the earlier empty search of `src`). |
| `application.properties` and `AgtCredentialProducer` | Prefix `tms.compliance`. Default `product-id` `TMS-Compliance`. |
| `DocumentType` and `TaxCode` | Comments say "taxi/courier TMS". |
| `tech.maola.invoicing.core` | `Order`, `Trip`, `Vehicle`, `DispatchService`, `BillingService`, `PaymentService`, `MulticaixaClient`, `TmsResource` (`/tms/order`, `/tms/vehicle`, `/tms/trip`). |

Proposed renames, for approval, not applied:

- `artifactId` to `quarkus-agt-fe` if that is the artifact other repositories will depend on. `groupId` `tech.maola.invoicing` can stay.
- Config prefix `tms.compliance` to `invoicing.ao` (and `invoicing.pt` for Fiskaly). This changes every `ConfigProperty` name.
- Leave package `tech.maola.invoicing`. It is already generic.
- Leave `DocumentType` and `TaxCode` enum constants. Change only the taxi/courier sentences in the javadoc.
- Move `core` out (item 8). Do not rename it in place.

## 6. Limits that block the gateway flow

| Limit | Evidence | New flow needs it? | Spec |
|---|---|---|---|
| Status other than `N` is rejected | `AgtDocumentBuilder.requireDocumentStatus` throws `UNSUPPORTED_DOCUMENT` unless the value is `"N"`. `toDocument` always passes `"N"`. | Yes for a correction: status `C` plus `rejectedDocumentNo`. `rejectedDocumentNo` is not found on `Invoice`. | **not verified** (finding 9 is in the gateway draft, not in this repo) |
| `NC`, `GF`, `AR`, `RC`, `RG` are rejected | `AgtSubmissionChecks.requireSupported` | `NC` and the receipt types, yes, once the document type for vouchers is chosen. `GF` stays rejected until question 9 in the gateway draft is answered. Voucher type: not found. | **not verified** |
| Currency other than `AOA` is rejected | `AgtSubmissionChecks.requireSupported` | Yes for a foreign-currency invoice. A BMS charge in AOA does not need this. No `currencyAmount` or `exchangeRate` field on `Invoice`. | **not verified** |
| Every line is product `SVC`, unit `UN` | `AgtDocumentBuilder.toLine` | Yes if a producer must send its own product code or unit (BMS service charge, voucher). A ride line can live with `SVC` / `UN` only if that is accepted. | **not verified** |
| `documentNo` is generated inside the library | `AgtDocumentBuilder.documentNo` | Yes. Gateway numbering requires the caller to supply the number. | **not verified** |
| `creditAmount` is always the line net | `AgtDocumentBuilder.toLine` puts `lineNet` into `creditAmount` for every document type | Open. A normal invoice may need a different amount field. Not verified. | **not verified** |
| `establishmentNumber` is `"1"` | `AgtSeriesService.register` | Open for a taxpayer with more than one establishment. | **not verified** |
| `taxCountryRegion` is `"AO"` | `AgtDocumentBuilder.toLine` | Open for Cabinda (`AO-CAB`). | **not verified** |

## 7. Failure outcomes the gateway can rely on

Classification is `AgtOutcomeClassifier`. Mutating services are `registarFactura`, `solicitarSerie`, and `validarDocumento`. `obterEstado`, `consultarFactura`, `listarSeries`, and `listarFacturas` are not in that list.

| Outcome | Signal | Where |
|---|---|---|
| Never left the machine: `ConnectException`, `UnknownHostException`, `HttpConnectTimeoutException`, `SSLHandshakeException` | `AgtRetryableException`, code `AGT_RETRYABLE` | `AgtOutcomeClassifier.io` via `notSent` |
| 429 or E98 | `ComplianceException`. Code `E98` when both `idError` and `descriptionError` are present. Code `"429"` otherwise. | `AgtOutcomeClassifier.http`. This is not a retryable type and not `UnknownOutcomeException`. |
| Unknown on a mutating call: any other `IOException` (including `HttpTimeoutException`), HTTP 500–599, HTTP 200 with a blank or unparseable body | `UnknownOutcomeException`. For `registarFactura`, `AgtRegistarService.submit` rebuilds it with `submissionUUID` and the document numbers. | `AgtOutcomeClassifier.http` / `io`, then `AgtRegistarService.submit` |
| Unknown on interrupt of a mutating call | `UnknownOutcomeException`, interrupt flag restored | `AgtOutcomeClassifier.interrupted` |
| Read-only failure (`obterEstado`, `consultarFactura`, and the list calls), including 5xx and `IOException` | `AgtRetryableException` | `AgtOutcomeClassifier` |

The client cannot tell that the request bytes were written to the socket. `notSent` looks only at the exception class. `JdkAgtHttpSender.send` calls `HttpClient.send` and returns the status, or throws. A `HttpTimeoutException` is treated as unknown on `registarFactura` even when the timeout happened while the body was still being written. The SENDING step in the gateway draft is outside this library. After a process crash the library has no attempt record.

`consultarFactura` used as a lost-response probe does not throw `UnknownOutcomeException` on a timeout. It throws `AgtRetryableException`. The gateway should retry the probe, not treat a probe timeout as "AGT never received the invoice".

Result codes the client already maps in `AgtStatusService.query`, also described on `AngolaComplianceAdapter`:

| `resultCode` | `SubmissionResult` |
|---|---|
| 0 | accepted |
| 1 | accepted if that document is `V`, otherwise rejected |
| 2 | rejected |
| 7 | pending |
| 8 | pending |
| 9 | cancelled |
| anything else | `ComplianceException` `AGT_UNKNOWN_RESULT_CODE` |

## 8. Sample package `tech.maola.invoicing.core`

Nothing under `adapter`, `domain`, `spi`, `facade`, or `selector` imports `tech.maola.invoicing.core`.

`core` depends on the facade: `BillingService.invoiceTrip` calls `ComplianceFacade.submit`. Inside `core`, `TmsResource` wires `DispatchService` and `BillingService`. Tests: `BillingIntegrationTest`, `MulticaixaClientTest`.

Proposal: move `tech.maola.invoicing.core` and those two tests to the ride backend, or to a Maven module that is not on the gateway classpath. The protocol client does not need `Order`, `Trip`, `Vehicle`, or Multicaixa.

## Questions before step 2

1. Which of the limits in section 6 should step 2 lift? Status `C`, `NC`, `AR`/`RC`/`RG`, non-AOA, caller-supplied `documentNo`, and caller-supplied product code and unit are the ones the gateway draft names. `GF`, `creditAmount`, establishment, and tax region are open.
2. Should the gateway call `AgtClient` for `listarSeries` and `consultarFactura`, or should those two methods be added to `InvoiceComplianceAdapter`?
3. Should `JwsSigner` become a port in this step, or stay the concrete assumed payload until AGT confirms the bytes?
4. Confirm the renames in section 5 and the move in section 8. Config prefix renames touch `AgtCredentialProducer` and `application.properties`.
5. For several taxpayers in one process, is constructing one `HttpAgtClient` per NIF enough, or do you want the `TenantEmitterRegistry` mentioned in `AgtCredentialProducer` now?
