# Data, privacy and security discovery

This is a working register and assessment outline, not a completed DPIA, legal opinion or permission to collect data.

## Source register

| Candidate source | Intended use | Rights and access | Next action |
|---|---|---|
| MDPCZ public register | Practitioner registration verification | Unconfirmed | Ask authority about reuse, verification and refresh terms |
| HPA registered facilities | Facility verification | Unconfirmed | Obtain written permission and permitted format |
| Zimbabwe Geoportal healthcare facilities | Facility/geography discovery | Unconfirmed | Review licence, provenance and quality with owner |
| Impilo and other professional councils | Discovery or verification | Unconfirmed; no integration assumed | Establish authority, permitted access and agreement |
| Provider submissions | Listings, prices, availability and aid | Authority and terms unconfirmed | Define submission, claim verification and correction process |

Before use, record source owner, licence/contract, scope, permitted purpose, restrictions, lawful basis, access method, evidence, refresh frequency and responsible reviewer. Public visibility alone is not a reuse licence. Quarantine imports, review ambiguous matches, retain provenance and provide audited rollback. Never scrape without authorisation.

## DPIA work items

Identify controller and processors; map data subjects, fields, purposes, flows, hosting and transfers; determine lawful basis and notices with qualified counsel; assess necessity, proportionality, risks and safeguards; establish retention, deletion, rights handling, incident response and processor agreements. Obtain DPO and appropriate legal approval before live personal data. No clinical records are in the MVP.

## Threat model starting points

| Threat | Proposed control | Evidence needed |
|---|---|---|
| Cross-tenant access | Deny-by-default role, tenant, ownership and delegation checks | Negative endpoint tests |
| Credential compromise | MFA, rate limits, secure sessions and recovery | Authentication and recovery tests |
| Import poisoning | Source approval, staging and human review | Import and rollback tests |
| Double booking | Idempotency, capacity locking and explicit states | Concurrent booking tests |
| Sensitive data leakage | Data minimisation, encryption, redacted logs and restricted exports | Access review and penetration test |
| Data loss | Encrypted backups, WAL and recovery procedures | Restore drill against RPO 4h/RTO 8h |

## Pilot discovery

Interview patients and providers in the proposed pilot locations about discovery, fees, aid, appointment workflow, connectivity, willingness to pay and data access. Record consent, findings, sample and limitations without assuming partnerships. Product and business owners decide pilot continuation from the evidence.
