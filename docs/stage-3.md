# Stage 3 foundation

Migration V2 introduces source permission evidence, geography, catalogue versions, import staging and conflict records. The acquisition module contains initial review state rules. These are building blocks only: no import endpoint, publication or rollback operation is enabled.

Before use, ensure the migration role is authorised to enable PostGIS, implement access-controlled transactional import and review workflows, validate and normalise CSV/XLSX/JSON, implement candidate matching, auditing and reversible publication, and test the schema on PostgreSQL/PostGIS. The schema alone cannot enforce every cross-record invariant, including matching province for locality/district links or catalogue parent version. Those invariants require transactional application checks and tests before write access is exposed.

The ten provinces, district taxonomy and pilot catalogue must be seeded only after their source and authority are approved. No source permission or pilot data approval is assumed. Stage 3's exit gate remains open until the approved data and complete import, review, publication, rollback and quality workflows have been tested end to end.
