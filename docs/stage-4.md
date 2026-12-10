# Stage 4 directory foundation

Migration V3 models facilities, practitioners, affiliations, offerings, effective-dated prices, aid acceptance, verification decisions and correction requests. Directory policy defines basic freshness and booking eligibility rules. No provider data is seeded, and no directory API or publication is enabled.

Stage 4 remains incomplete: provider onboarding, claim authority, staff review, corrections, schedules, profile attributes, public projections and dashboard workflows need implementation. The database schema also requires enforcement of cross-table invariants (including department/facility and catalogue term types), immutable verification history, tenant authorization, audit and data-source approval at the transactional service boundary. The freshness and booking policies are not connected to any endpoint.

Stage 2 authorization, operational security and Stage 3 import/publication remain unfinished prerequisites. Test migrations on PostgreSQL/PostGIS, complete integration and negative authorization tests, and obtain approved pilot sources and provider review before any release. The stage exit gate is not met.
