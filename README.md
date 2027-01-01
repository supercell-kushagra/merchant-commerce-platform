# Merchant Commerce & Order Management Platform

A multi-merchant marketplace backend and web app. A customer checks out products from several merchants in one payment; each merchant then accepts, rejects and fulfils its own part of the order independently.

The project focuses on the backend problems that make this hard:

- reserving stock for every item in a checkout atomically, with no overselling under concurrent purchases;
- payment outcomes that can be **unknown** (timeouts, missing callbacks), late or duplicated;
- refunds that must never exceed what was captured, and must survive failed attempts;
- races between merchants, administrators and scheduled jobs acting on the same order;
- reliable event publishing (transactional outbox) and idempotent consumers.

**Live demo:** https://marketplace.kushagrarawat.dev (one-click sign-in as a customer or a merchant on the login page).

**Built around it:** an [AI support agent](https://github.com/supercell-kushagra/support-agent-platform) in Python answers questions about orders and asks a person before it cancels anything, through the `helpdesk` module here. A [review agent](https://github.com/supercell-kushagra/pr-review-agent) is measured on changes to this code.

> **Status:** in active development. Implemented so far: authentication with three roles; merchant onboarding, products and stock; cart and checkout with stock reservation and expiry; payments through a simulated provider with signed webhooks and reconciliation; merchant accept/reject, shipping and delivery with a response deadline, and admin cancellation; refunds paid back automatically with retries, reconciliation and admin escalation. Events are published to Kafka through a transactional outbox and consumed idempotently (immediate refund trigger, admin order timeline), with dead-letter topics. An admin dashboard shows trading, the order pipeline and anything needing attention; the live site has demo stores with product photos and one-click demo sign-in as a customer or a merchant. See [Build order](docs/architecture/ARCHITECTURE.md#14-build-order).

## Architecture

A **modular monolith**: one Spring Boot application with enforced module boundaries, one PostgreSQL database as the source of truth, and Kafka for events published after commit. The full design, including transaction boundaries and why Kafka is kept out of invariant-protecting paths, is in [docs/architecture/ARCHITECTURE.md](docs/architecture/ARCHITECTURE.md).

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 4, Spring Security 7, Spring Data JPA, Flyway |
| Data and messaging | PostgreSQL 17, Apache Kafka 4 (KRaft) |
| Frontend | React 19, TypeScript, Vite, Tailwind CSS |
| Testing | JUnit 5, Testcontainers (real PostgreSQL and Kafka), ArchUnit |
| Delivery | Docker Compose, GitHub Actions |

## Running locally

Prerequisites: Java 21, Docker, Node.js 26.

```bash
# 1. Start PostgreSQL (host port 15432) and Kafka (9092)
docker compose -f infrastructure/compose.local.yaml up -d

# 2. Start the backend on http://localhost:8080
#    The two variables create a demo administrator on first start.
cd backend
BOOTSTRAP_ADMIN_EMAIL=admin@demo.local BOOTSTRAP_ADMIN_PASSWORD=change-me-please ./mvnw spring-boot:run

# 3. In another terminal, start the frontend on http://localhost:5173
cd frontend
npm install
npm run dev
```

The Vite dev server proxies `/api` to the backend, so the browser sees a single origin, as in production.

## Demo payments

No real money moves. A built-in payment simulator plays the payment provider and calls the app back with signed webhooks. The card number picks how the simulated provider behaves:

| Card number | What happens |
|---|---|
| `4242 4242 4242 4242` | Payment succeeds |
| `4000 0000 0000 0002` | Declined; the stock is released and the customer can retry for 15 minutes |
| `4000 0000 0000 0119` | The provider times out after charging: the payment is UNKNOWN until reconciliation finds the capture |
| `4000 0000 0000 0259` | Succeeds, but the webhook is delivered twice and then followed by a stray failure |
| `4000 0000 0000 9995` | The provider never answers: UNKNOWN, reconciled with backoff, escalated to admins after 30 minutes |
| `4000 0000 0000 0077` | Payment succeeds; if the order is later refunded, the first refund fails and the automatic retry succeeds |
| `4000 0000 0000 5126` | Payment succeeds; the first refund goes through but the provider's reply times out (UNKNOWN until reconciled) |
| `4000 0000 0000 3063` | Payment succeeds; every refund is declined, so after 5 attempts it is escalated to admins |

Refunds start automatically when a seller rejects (or misses the 24-hour deadline for) an order, or an admin cancels one.

## Tests

```bash
cd backend && ./mvnw verify      # unit, integration (Testcontainers) and architecture tests; needs Docker
cd frontend && npm run lint && npm run build
```

## Deployment

Every push to `main` that passes CI is built into ARM container images and deployed to a single server running Docker Compose behind Caddy (automatic HTTPS). See [the deployment runbook](docs/operations/DEPLOYMENT.md) and section 11 of [the architecture](docs/architecture/ARCHITECTURE.md).

## Repository layout

```
backend/         Spring Boot application (one package per business module)
frontend/        React single-page app (customer, merchant and admin areas)
infrastructure/  Docker Compose files for local development and deployment
docs/            Architecture and design documents
```
