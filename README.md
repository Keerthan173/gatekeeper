# GateKeeper

A multi-tenant API gateway platform built with Spring Boot microservices.
Companies (tenants) configure routes, rate limits, timeouts, idempotency and header rules.
The gateway applies them to live traffic, and analytics shows what happened.

## Architecture

```
 Platform Admin / Tenant Admin
            |
            v
 +---------------------+   route config     +------------------+
 | api-management      | -----------------> |  MySQL           |
 | (control plane)     |                    +------------------+
 | :8081 + dashboard   |
 +----------+----------+
            | config-changed event (Kafka)
            v
 +---------------------+  rate limit /      +------------------+
 | smart-gateway       |  idempotency       |  Redis           |
 | (data plane) :8080  | -----------------> +------------------+
 +----------+----------+
            | forwards to tenant backend
            | access event (Kafka)
            v
 +---------------------+   stores           +------------------+
 | analytics :8082     | -----------------> |  MongoDB         |
 +---------------------+                    +------------------+
```

| Service | Port | Responsibility |
|---|---|---|
| api-management-service | 8081 | Organizations, tenant admins, routes, versions, audit, dashboard UI |
| smart-gateway-service | 8080 | Route matching, rate limiting, idempotency, header rules, timeouts, forwarding |
| analytics-service | 8082 | Consumes access events, stores them, serves usage statistics |

## Key ideas

- **Control plane vs data plane.** Configuration and live traffic are separate services.
- **Multi-tenancy.** An organization is the tenant. The first path segment is the tenant slug
  (`/amazon/orders/**`), and a route is identified by `organization + route id`.
- **Two separate identity systems.** GateKeeper management users are not tenants' customers.
  Customer tokens pass through the gateway untouched.
- **Live configuration.** Route changes are pushed over Kafka, so the gateway needs no restart.
- **Versioning vs auditing.** Every route change creates a version snapshot (what it looked like)
  and an audit record (who did what).
- **Idempotent POSTs.** `Idempotency-Key` is stored in Redis and the response is replayed on retry.
- **Tenant isolation in analytics.** The organization comes from the JWT, never from the request.

## Run it

Requirements: Java 21+, Maven, Docker, MySQL 8 running locally.

1. Create the database: `CREATE DATABASE gatekeeper_management;`
2. Set your MySQL root password as an environment variable:
   - Windows PowerShell: `$env:DB_PASSWORD="your-password"`
   - Linux/macOS: `export DB_PASSWORD=your-password`
3. Start the infrastructure (redis, kafka, mongodb, and httpbin as a demo backend on :8090):
   ```
   docker compose up -d
   ```
4. Start `api-management-service`, `smart-gateway-service` and `analytics-service`.
   Flyway creates the schema and seeds the platform accounts on first start.
5. Open http://localhost:8081 and sign in as `platform-admin`.

> The JWT secret and the gateway service password in `application.properties` are demo defaults.
> Override them with `GATEKEEPER_JWT_SECRET` and `GATEKEEPER_GATEWAY_PASSWORD` for any real deployment.

## Gateway behaviour

| Situation | Response |
|---|---|
| No route matches | 404 |
| Method not allowed on the route | 405 with `Allow` header |
| Rate limit exceeded | 429 with `Retry-After` |
| Missing `Idempotency-Key` on an idempotent POST | 400 |
| Same key, same request | Stored response replayed, `Idempotent-Replayed: true` |
| Same key, different body | 422 |
| Target too slow | 504 |
| Target unreachable | 502 |
| Redis unavailable | 503 (fails closed) |