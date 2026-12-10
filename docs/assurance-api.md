# Assurance API

The base path is `/api/v1/assurance`. Anonymous clients can read `GET /bulletin`. Patient operations require a verified booking bearer identity. Staff operations require MFA and current operations membership. The authorised role is shown below. Evidence fields take opaque case, artifact or evidence identifiers of up to 160 characters.

## Public and patient

| Method and path | Request |
|---|---|
| `GET /bulletin` | Returns approved public incident updates, promoted release notes, open expansion provinces and `rankingVersion` |
| `POST /corrections` | `offeringId`, `category`, `details`. Returns the pending correction reference. Categories are `REGISTRATION`, `PRICE`, `CONTACT`, `LOCATION`, `ACCESSIBILITY` and `MEDICAL_AID` |
| `GET /privacy/requests` | Returns the subject's recent requests and decisions |
| `POST /privacy/requests` | `kind` and optional `details`. Kinds are `ACCESS`, `CORRECTION`, `DELETION`, `RESTRICTION` and `LIFT_RESTRICTION` |
| `POST /privacy/requests/{id}/cancel` | Cancels an open request owned by the subject |
| `GET /privacy/requests/{id}/export` | Uses `dataset=account`, `appointments` or `payments`, with optional `after`. The no-store JSON response contains `dataset`, `records` and a nullable `next` cursor |

## Staff

Staff paths below are relative to `/api/v1/assurance/operations`.

| Method and path | Role and input |
|---|---|
| `GET /queue`, `GET /freshness` | Operator or auditor. Lists checks, due work and aggregate verification gaps |
| `GET /contacts`, `POST /contacts/{id}/verify` | Operator or auditor reads outstanding contact work, with optional `after` offering cursor. Operator verifies the current snapshot with `evidence` |
| `POST /queue/refresh` | Operator. Queues due checks and runs configured privacy redaction |
| `POST /controls/{code}/owner` | Operator. `owner` |
| `POST /runs/{id}` | Operator. `action` of `PASS`, `FAIL` or `VERIFY` and `evidence`. Failure also requires `actionOwner` and `actionDue`. A different operator records verification |
| `GET /privacy`, `GET /privacy/{id}` | Privacy officer. Queue metadata and audited case detail |
| `POST /privacy/{id}` | Privacy officer. `action` of `REVIEW`, `COMPLETE` or `DECLINE`. Completion and refusal require `evidence` and the requester-facing `message` |
| `POST /audit/search` | Auditor. `from`, `to`, `caseReference`, optional `before` event cursor. ISO calendar dates in Zimbabwe time |
| `GET /releases`, `GET /incidents` | Operator or auditor. Lists changes or incidents with internal evidence |
| `POST /releases` | Operator. `version`, `artifact`, `scope`, `readinessReference`, `rollbackReference`, `minimumRequests`, `maxP95Ms`, `maxErrorBps` and optional `flagCode` |
| `POST /releases/{id}` | Release authority for `CANARY` and `ASSESS`. Operator for `ROLLBACK`. All actions take `evidence`. Canary also takes `percent`. Assessment also takes `requests`, `errors`, `p95Ms` and a `releaseNote` for a passing result |
| `POST /incidents` | Operator. `service`, `severity`, `owner` and `evidence` |
| `POST /incidents/{id}` | Operator for internal updates. Release authority to publish or independently review. `state`, `evidence`, optional `publish`, `title`, `message` and `reviewDue` when resolving |
| `GET /commercial-preview`, `GET /commercial-reviews` | Finance operator. Preview requires `from` and `to` for completed days |
| `POST /commercial-reviews` | Finance operator. `from`, `to`, `ledgerReference` and `findingReference` |
| `GET /roadmap`, `POST /roadmap` | Operator or auditor reads. Operator proposes with `topic`, `discoveryReference` and `riskReference` |
| `POST /roadmap/{id}` | Independent release authority. `state` of `PLAN` or `DEFERRED`, with `evidence` |

Create operations return a JSON `id`. Invalid fields return 400, invalid permissions return 403, unavailable resources return 404 where applicable, and conflicting decisions return 409. Successful decisions without a response document return 204. Release actions return the new `state`. Existing booking bearer authentication and JSON content negotiation apply.
