# Stage 2 engineering foundation

This repository contains an initial development skeleton, not an approved production environment. Java 21, Maven, Node 22 and Docker Compose are required. Set `DATABASE_PASSWORD`, `KEYCLOAK_ADMIN_USER` and `KEYCLOAK_ADMIN_PASSWORD` in the shell, then run `docker compose up --build`. Compose now imports the development `zimedis` realm. See the [Stage 6 notes](stage-6.md) for booking sign-in. The local identity container uses ephemeral storage and development mode.

Run `mvn verify` in `backend` and `npm ci`, `npm run typecheck`, `npm run build` in `frontend`. Health is exposed at `/actuator/health`. Other API paths require a valid issuer token. PostgreSQL is not exposed on the host. Do not place secrets in source control or use production data locally.

Stage 6 adds the development realm and implements PKCE, provider MFA, tenant and delegation checks, idempotency, and an audit history for booking. Outstanding Stage 2 work includes staging and production infrastructure, identity provisioning and app-wide security controls, vulnerability and image scanning, TLS, operational monitoring, backup and recovery. The Stage 2 release gate remains open.
