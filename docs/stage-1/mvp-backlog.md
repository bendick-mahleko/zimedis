# MVP scope and initial backlog

Status: proposed; product owner approval outstanding. Priorities are provisional allocations of the SRS, not a replacement for individual requirement review.

## Scope

Anonymous discovery of verified or visibly stale-labelled facilities and practitioners; geography and service filters; profiles; equivalent-offering comparison; dated prices and medical-aid acceptance; patient appointment requests and contact-only listings; provider request management; verification and administration; SMS/email; consent, security and audit. English is the initial language. Pilot geography is Harare, Bulawayo and Manicaland, subject to partners and data rights.

Payment, diaspora, AI, referrals, outreach, reviews, external scheduling and institutional integration are gated later work. Clinical records, diagnosis, prescribing, claims, emergency dispatch and hospital ERP are outside the MVP.

## Ordered backlog

| ID | Outcome | SRS group | Acceptance evidence | Dependency |
|---|---|---|---|---|
| B01 | Agree scope, roles and source rights | CPA, DAT | Approved decision log and source permissions | Stakeholder appointments |
| B02 | Secure delivery and identity foundation | IAM, CPA, NFR | MFA and tenant isolation tests; CI and restore evidence | Hosting decision |
| B03 | Geography and service catalogue | GEO, SVC | Ten provinces, distinct district types, aliases and source evidence | Taxonomy decision |
| B04 | Staged imports and verification | DAT, FAC, PRC | Duplicate and stale records handled; rollback audited | Source permission |
| B05 | Provider profiles, affiliations, prices and aid | FAC, PRC, PRCOST, MA | Per-location details and freshness visible | B03, B04 |
| B06 | Public search and comparison | SRC, CMP | TC-001 and TC-002; no paid ranking | B05; ranking decision |
| B07 | Request booking and provider queue | APT, IAM | TC-003 and TC-005; pending never shown as confirmed | B02, B05 |
| B08 | Notifications and operations | NOT, ADM | Delivery failure isolated; monitoring and support runbooks | B07; provider selection |
| B09 | Pilot release | NFR, CPA | P0 tests, UAT, security/privacy sign-off, restore and rollback | B01-B08 |

Definition of ready: owner, requirement references, acceptance criteria, dependencies and data authority identified. Definition of done: reviewed implementation, appropriate tests and accessibility, security, documentation and operational evidence; no unresolved release-blocking defect.
