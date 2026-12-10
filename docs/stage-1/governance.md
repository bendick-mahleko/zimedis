# Governance, decisions and risks

## Roles and cadence

Named appointments are outstanding. Product owner decides scope and priorities; delivery lead coordinates backlog and risks; architect owns design and technical decisions; clinical adviser reviews clinical safety and wording; DPO owns privacy assessment and rights processes; QA lead owns acceptance evidence; business lead owns pilot and commercial validation; security/operations lead owns incidents, recovery and release readiness. One person may hold multiple roles if conflicts are managed.

Proposed weekly delivery and risk review, fortnightly stakeholder review, and explicit release review. Changes record rationale, affected requirements, owner, decision and date. Production approval requires the product owner, architect, clinical adviser, DPO, QA and business lead identified in the SRS.

## Decision log

| Decision | Owner role | Needed by | Status / evidence |
|---|---|---|---|
| MVP scope and individual requirement allocation | Product owner | Before build commitment | Open; backlog proposed |
| Hosting vendor, jurisdiction and recovery | Architect, DPO, operations | Before production environment | Open |
| District taxonomy and service catalogue authority | Product owner, clinical adviser | Before publication | Open |
| Data reuse permissions and verification process | Data governance, legal | Before each import/publication | Open |
| Pilot partners, sites and operating model | Business lead | Before pilot | Open; no partner confirmed |
| Ranking bounds and missing-data treatment | Product owner, clinical/legal | Before comparison release | Open; SDD defaults proposed |
| Retention, lawful basis and cross-border processing | DPO, legal | Before live personal data | Open |
| Load and constrained-network test profile | Architect, QA | Before release testing | Open |
| Messaging provider and sender registration | Operations, business | Before live notification | Open |

## Initial risk register

| Risk | Impact | Proposed treatment | Accountable role | Status |
|---|---|---|---|---|
| Data licence or register access unavailable | Directory cannot be populated lawfully | Obtain written rights; use authorised submissions and manual verification | Data governance | Open |
| Stale or incorrect provider information | Patients receive misleading results | Provenance, review cadence, correction workflow and stale labels | Product owner | Open |
| Weak demand or provider participation | Pilot does not sustain service | Interview users and providers; measure conversion and willingness to pay | Business lead | Open |
| Booking conflict or misleading status | Missed care and loss of trust | Request mode, idempotency, capacity tests and explicit confirmation | Architect | Open |
| Privacy breach or excessive collection | Harm and legal exposure | DPIA, minimisation, access control, encryption and incident drills | DPO/security | Open |
| Recovery or hosting fails targets | Service interruption and data loss | Assess host, backups, restore drills and availability | Operations | Open |
| Cost and working capital exceed forecast | Delivery interruption | Validate monthly cash flow and review spending | Business lead | Open |

Review risks weekly; record a named owner, likelihood, impact, mitigation due date and acceptance decision before closure. Escalate unresolved release blockers to the release authority.
