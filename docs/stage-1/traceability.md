# Initial requirements traceability

This is group-level planning traceability. The individual requirement-to-design-to-test matrix remains open and must be completed before the P0 release gate. Test IDs below refer to SRS v1.1; no test has yet been executed.

| SRS groups | Proposed design / build | Acceptance evidence | Status |
|---|---|---|
| IAM, CPA | Identity, consent, tenant and delegation policies; B02/B07 | TC-005; rights and revocation tests | Planned |
| GEO, FAC, PRC, SVC, SRC | Reference data, directory, search; B03-B06 | TC-001, TC-004 | Planned |
| CMP, PRCOST, MA | Dated offerings and explainable comparison; B05-B06 | TC-002 | Planned |
| APT | Request workflow, capacity and idempotency; B07 | TC-003 | Planned |
| DAT | Approved staging, verification and rollback; B04 | TC-004 | Planned |
| NOT, ADM | Outbox, messages, operational workflows; B08 | TC-008 and access/export tests | Planned |
| NFR | Performance, accessibility, security, availability and recovery; B02/B09 | TC-009, TC-010 and security evidence | Planned |
| PAY, DIA; AI; OUT, REF; SUB, REV | Gated post-MVP workstreams | TC-006, TC-007, TC-008, TC-011 as applicable | Deferred; approvals required |

Release requires all applicable P0 acceptance tests, approved data permissions, privacy/security sign-off, UAT, monitoring, restore and rollback. Record individual requirement IDs, design references, test cases, execution results, defects and approvers in the detailed matrix.
