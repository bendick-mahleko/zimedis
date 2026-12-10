# Stage 2 engineering foundation

This repository contains an initial development skeleton, not an approved production environment. Java 21, Maven, Node 22 and Docker Compose are required. Set `DATABASE_PASSWORD`, `KEYCLOAK_ADMIN_USER` and `KEYCLOAK_ADMIN_PASSWORD` in the shell, then run `docker compose up --build`. Create a `zimedis` realm in the local Keycloak instance before testing JWT authentication. This development identity container uses ephemeral storage and development mode; it is not suitable for staging or production.

Run `mvn verify` in `backend` and `npm ci`, `npm run typecheck`, `npm run build` in `frontend`. Health is exposed at `/actuator/health`. Other API paths require a valid issuer token. PostgreSQL is not exposed on the host. Do not place secrets in source control or use production data locally.

Outstanding Stage 2 work: production/staging infrastructure and credentials; Keycloak realm configuration, PKCE/BFF and privileged MFA; resource-level tenant, ownership and delegation enforcement; API correlation/idempotency and audit integration; worker execution and delivery; integration tests with real services; vulnerability/image scanning and deployment pipeline; TLS and reverse proxy; metrics/alerting; encrypted backup/WAL, restore and rollback exercises. The Stage 2 exit gate remains open until these controls are implemented and verified.
