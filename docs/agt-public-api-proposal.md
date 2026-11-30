# Public AGT API proposal

Step 1 only. No production code. Nothing is committed.

The new types live in `tech.maola.invoicing.adapter.angola`, the same package as the package-private builders. A public class there can call them. The existing classes stay package-private. Making them public is not needed: one new interface and one new implementation are the only types another repository has to call.

`AgtRetryableException` is a subclass of `ComplianceException`. A caller that wants a known rejection has to exclude `AgtRetryableException` first.

## 1. Build and sign a batch, no network

Already done inside `AgtRegistarService.submit` (`src/main/java/tech/maola/invoicing/adapter/angola/AgtRegistarService.java`). That method does all of the following and then posts:

- `AgtSubmissionChecks.check` rejects an empty batch, a batch over the cap, an issuer NIF that is not the emitter, a non-AOA currency, document types `NC`, `GF`, `AR`, `RC`, and `RG`, a line net that is not quantity times unit price, a tax not rounded up to the next cent, a missing or unknown exemption, and totals that do not add up. This happens before HTTP.
- `AgtCall.envelope` writes `schemaVersion` `1.0`, a new `submissionUUID`, `taxRegistrationNumber`, `submissionTimeStamp`, and `softwareInfo`.
- `AgtSignatures.softwareInfo` and `AgtSignatures.signDocument` (`AgtSignatures.java`) produce `jwsSoftwareSignature` and `jwsDocumentSignature` through `JwsSigner.sign`. A null private key returns a string that starts with `jws-stub:`.
- `AgtDocumentBuilder.documents` (`AgtDocumentBuilder.java`) writes each document, including `documentNo` from `DocumentIdentity` when present.

Missing: a result that stops before `agt.registarFactura`. `submit` always posts. Nothing returns the request map, the submission UUID, the document numbers, and the signature strings as one immutable value. Username and password are not in that map. `AgtHttpTransport.headers` puts them in headers only.

## 2. Send a signed batch

`AgtRegistarService.submit` calls `AgtClient.registarFactura`. `AgtOutcomeClassifier` chooses the exception. `submit` then:

- rethrows `UnknownOutcomeException` with the `submissionUUID` and the document numbers
- throws `ComplianceException` when `errorList` is not empty, using the first `idError` and `descriptionError`
- throws `ComplianceException` code `AGT_SUBMIT_REJECTED` when `requestID` is missing
- returns pending `SubmissionResult` rows whose authority reference is `requestID + "|" + documentNo`

Missing: posting a request that was already built. `submit` builds a new UUID and signs again on every call. The signed batch has to be posted as it is, more than once, with no new signature.

## 3. Poll `obterEstado` only

`AgtStatusService.query` (`AgtStatusService.java`) builds the `obterEstado` request with `AgtCall.envelope`, `AgtSignatures.signRequest(nif, requestId)`, and `requestID`. It maps `resultCode`:

| resultCode | Today |
| --- | --- |
| 0 | accepted, then `consultarFactura` |
| 1 | accepted only when that document’s `documentStatus` is `V`; otherwise rejected. A missing document throws `AGT_DOCUMENT_MISSING` |
| 2 | rejected |
| 7 | pending |
| 8 | pending |
| 9 | cancelled |
| anything else | `ComplianceException` code `AGT_UNKNOWN_RESULT_CODE` |

`perDocumentStatus` reads `documentStatusList`. `perDocErrors` turns `errorList` into one string. `AgtClient` says each entry has `documentNo`, `documentStatus` `V` or `I`, and `errorList`. The in-memory fake also returns `requestErrorList`. `query` does not read `requestErrorList`.

Missing: a poll that does not call `consultarFactura`, and a typed list of documents with status `V` or `I` and the AGT error codes. Today code 0 never reads `documentStatusList`, and code 1 is evaluated for the one document in `requestID|documentNo`.

Read-only failures, including `obterEstado`, stay `AgtRetryableException`. `obterEstado` is not a mutating service in `AgtOutcomeClassifier.mutating`.

## 4. Request a series and list series

`AgtSeriesService.register` (`AgtSeriesService.java`) calls `solicitarSerie`. The request is the envelope, `jwsSignature` from `signRequest(nif, "")`, `seriesYear`, `documentType`, `establishmentNumber` `"1"`, and `seriesContingencyIndicator` (`N` when null). `requireSeriesYear` allows the clock’s year, and the next year only after 15 December. The source marks that December rule as unverified. Result code 9 throws `ComplianceException` `CANCELLED`. Codes 7 and 8 throw `AGT_SERIES_NOT_FINAL`. Any other code except 0 throws `AGT_SERIES_REJECTED`. `UnknownOutcomeException` is rethrown with the series year and document type. On code 0 it reads `seriesFEResult.seriesCode`, `authorizedQuantity`, `firstDocumentNo`, and `lastDocumentNo`, and returns a `Series`. `Series` also carries Portugal fields (`authorityValidationCode`) and the request’s `validFrom` and contingency indicator.

`listarSeries` is only `AgtClient.listarSeries` and `HttpAgtClient.listarSeries`, which post the given map. `InMemoryAgtClient.listarSeries` returns `{"series": []}`. No class builds a `listarSeries` request or reads a series out of the response.

Missing: a typed series result with only series code, document type, year, authorised quantity, first document number, and last document number. Listing has no builder and no parser.

## 5. Query one document

`AgtStatusService.fetchReportUrl` calls `consultarFactura` with the envelope, `signRequest(nif, documentNo)` stored under `jwsSignature`, and `invoiceNo`. It reads `document.reportUrl` and nothing else. `fetchQr` returns that URL. `InMemoryAgtClient.consultarFactura` returns `documentNo`, `documentStatus` `V`, and `document` (the stored document plus `reportUrl` and `jwsSignature`). `AgtClient` describes the same three top-level fields.

Missing: a typed consult result, and a call that is not a side effect of an accepted poll.

## Proposed public types

```java
package tech.maola.invoicing.adapter.angola;

public interface AgtFe {
    SignedBatch sign(List<Invoice> invoices);
    String send(SignedBatch batch);
    AgtPoll poll(String requestId);
    AgtSeries requestSeries(DocumentType documentType, int seriesYear, String contingencyIndicator);
    AgtDocument consult(String documentNo);
}
```

`AgtFeClient` is a public final class in the same package. It implements `AgtFe`. Its constructor is the seventh method. It has no other methods. Each operation delegates to a package-private collaborator that calls the existing classes.

`listSeries` is not on this interface yet. The code does not say what the `listarSeries` request or a series row contains. See the questions.

`SignedBatch` is a public record: `submissionUuid`, `documentNumbers`, `request`, `signatures`. `request` is the map `registarFactura` posts. It has no username, password, or private key. `signatures` is every `jwsSoftwareSignature` and `jwsDocumentSignature` string in that map, so a caller can reject a value that starts with `jws-stub:` without walking the map. The record copies the lists and deep-copies the map into unmodifiable ordered maps. `send` posts that map. It does not call `JwsSigner` again.

`AgtPoll` is a public record: `requestId`, `resultCode`, `status`, `documents`. `status` uses the table in section 3 for codes 0, 2, 7, 8, and 9 (`SubmissionResult.Status`: accepted, rejected, pending, pending, cancelled). `documents` is a list of `AgtDocumentOutcome(documentNo, documentStatus, errors)`. Code 1 is not given a single `status` here, because one request can contain both `V` and `I`. That choice is a question below.

`AgtSeries` is a public record: `seriesCode`, `documentType`, `seriesYear`, `authorizedQuantity`, `firstDocumentNo`, `lastDocumentNo`. `requestSeries` delegates to `AgtSeriesService.register` and copies those fields. It does not return the Portugal `Series` type.

`AgtDocument` is a public record of the fields this code actually reads from `consultarFactura`: `documentNo`, `documentStatus`, `reportUrl`. Further fields are a question below.

Exceptions, unchanged:

- `sign` throws the `ComplianceException` values `AgtSubmissionChecks` already throws. It does not call `AgtClient`.
- `send` throws `AgtRetryableException`, `ComplianceException`, and `UnknownOutcomeException` with the same codes and the same enrichment as `AgtRegistarService.submit`.
- `poll` and `consult` throw `AgtRetryableException` for a read-only failure, and `ComplianceException` for a known HTTP or AGT error, including `AGT_UNKNOWN_RESULT_CODE`.
- `requestSeries` throws the same exceptions as `AgtSeriesService.register`.

`AngolaComplianceAdapter.submit`, `queryStatus`, and `registerSeries` keep their current behaviour. `submit` may call the new package-private build method and then post, only if the request bytes and the exceptions stay the same. `queryStatus` may call the new poll mapping and then `consultarFactura` exactly when it does today. No change to `ComplianceFacade`, the Portugal types, `Domain.java`, or `DomainValue.java`.

## One taxpayer, outside CDI, several threads

```java
EmitterCredentialProvider emitter = new EmitterCredentialProvider(nif, username, password, emitterKey);
SoftwareCredentialProvider software = new SoftwareCredentialProvider(
        productId, productVersion, validationNumber, softwareKey);
AgtClient agt = new HttpAgtClient(
        baseUrl, "Username", "Password", connectTimeout, readTimeout,
        emitter, new JdkAgtHttpSender(connectTimeout));
AgtFe fe = new AgtFeClient(agt, software, emitter, Clock.systemUTC(), 30);
```

`AgtCredentialProducer` is not used. It builds one emitter from flat config.

The providers, the clock, and the collaborator fields are final and are not mutated after construction. `JwsSigner` has no instance state. `JdkAgtHttpSender` holds one `java.net.http.HttpClient`. `AgtHttpTransport` holds one `ObjectMapper` that is not reconfigured. A signed batch is immutable, so two threads can send the same batch. Each `sign` call builds its own maps.

## Test plan

Use a fake `AgtClient`. Do not open a socket and do not call the sandbox.

- `sign` does not call the fake. The same `SignedBatch` sent twice posts the same `submissionUUID`, document numbers, and signature strings. The posted map contains no username or password.
- A null signing key produces signatures that start with `jws-stub:`. The library still returns them.
- `send` maps an `errorList` to `ComplianceException`, a missing `requestID` to `AGT_SUBMIT_REJECTED`, and `UnknownOutcomeException` carrying the batch UUID and document numbers. `AgtRetryableException` propagates.
- `poll` does not call `consultarFactura`. Cover result codes 0, 1 with `V`, 1 with `I`, 2, 7, 8, 9, and an unknown code. Assert each document’s `V` or `I` and its error codes once their shape is confirmed.
- `requestSeries` returns the six series fields and the same exceptions as `register`, including `UnknownOutcomeException` with year and document type.
- `consult` calls `consultarFactura` with `invoiceNo` and does not call `obterEstado`.
- Existing `AngolaComplianceAdapter` tests, Portugal tests, and the HTTP tests for 401 HTML `Unauthorized`, 404 HTML, JSON `idError` `E98`, and plain 429 stay as they are.

`listSeries` tests wait on the questions below.

## Questions

1. What is the `listarSeries` request, and what fields does one series row have? The only implementation returns an empty list under the key `series` and never reads it. I have not put `listSeries` on `AgtFe`.
2. For `consultarFactura`, are `documentNo`, `documentStatus`, and `reportUrl` enough? Those are the only fields this code reads. `AgtClient` also mentions `jwsSignature`, totals, and lines inside `document`.
3. What is one entry of `documentStatusList.errorList`? `perDocErrors` stringifies the whole list. `registarFactura` uses `idError` and `descriptionError`. Is an `obterEstado` error the same pair? Is `requestErrorList` part of `AgtPoll`?
4. For result code 1, is the typed result only the per-document list (accepted when `V`, rejected otherwise), with no single status for the request? Today `query` answers that for one document number.
5. For result code 0, today’s `query` does not read `documentStatusList`. Should `AgtPoll.status` stay accepted and `documents` still list each `V` or `I`?
6. Should this library keep returning `jws-stub:` when the key is null, and leave the production refusal to the gateway?
7. `requestSeries` keeps `establishmentNumber` `"1"` and the December year window inside `AgtSeriesService`. Confirm that both stay.
8. Is the audited request body the `Map` that will be posted, or the JSON string produced at send time? This proposal stores the map.
9. `send` will post the same batch again when the caller asks. It will not remember an earlier `requestID` or an `UnknownOutcomeException`. Confirm that staying silent is the library’s job and the gateway’s rule is outside it.
