# Architecture: Merchant Commerce & Order Management Platform

**Status:** Approved for implementation (initial version). Decisions marked *Deferred* are taken in the slice that needs them.
**Scope:** High-level architecture, module ownership, transaction and asynchronous boundaries, reliability, security and deployment. Database schemas, API contracts and event contracts are designed per slice and recorded in their own documents.

---

## 1. Context

A multi-merchant marketplace: one customer checkout can contain products from several merchants. One **customer order** groups one **merchant order** per merchant, and each merchant fulfils independently. Payment is captured at checkout. Rejected or cancelled merchant orders are refunded in full.

The hard parts are correctness under concurrency, retries and ambiguous payment outcomes:

- Stock is reserved for every item in a checkout atomically, and never goes negative.
- A payment timeout is **UNKNOWN**, not failed. Stock stays reserved until the outcome is known.
- At most one captured payment attempt funds an order. Any other capture is refunded in full.
- Merchant actions (accept, reject, deadline rejection, admin cancellation, fulfilment progress) on one merchant order resolve by **first committed transition wins**.
- A refund **obligation** (what is owed) is separate from refund **attempts** (each try to pay it). Failed attempts never erase the obligation.
- Checkout, payment attempts, callbacks and refunds must be safe to repeat.

---

## 2. Architectural style

**Modular monolith.** One Spring Boot application, one PostgreSQL database, business modules separated by package with enforced dependency rules.

Why not microservices: the critical invariants span checkout, inventory, order and payment. In one database, each invariant can be protected by **one local transaction**. Splitting them into services would need sagas and compensations for rules that are currently a single `COMMIT`. There is one developer, no independent scaling need and no team boundary that would justify the cost. See §12 for what would change this.

```
React SPA (customer / merchant / admin areas, role-gated)
        │ same origin: Caddy serves the SPA and proxies /api      Payment-provider webhooks
        ▼                                                          (signature-verified)
┌──────────────────────── Spring Boot modular monolith ─────────────────────────┐
│ Domain modules                                                                 │
│   identity · merchant · catalog · cart · checkout (orchestration only)        │
│   inventory · order (customer + merchant orders, including fulfilment)        │
│   payment (attempts, webhook inbox, reconciliation)                           │
│   refund (obligations, attempts, execution, reconciliation)                   │
│   audit (admin action log) · ops (read-only monitoring queries)               │
│ Platform (shared, no business rules)                                           │
│   shared kernel (Money, IDs, Clock) · idempotency store · outbox + relay ·    │
│   processed-event / inbox tables · job claiming · PaymentGateway port +       │
│   simulator adapter · security · observability                                │
└───────────────────┬─────────────────────────────────┬─────────────────────────┘
                    ▼                                 ▼
             PostgreSQL (source of truth)      Kafka (facts published after commit)
```

---

## 3. Modules and ownership

Each piece of state has exactly one owning module. Only the owner writes its tables.

| Module | Owns | Main operations |
|---|---|---|
| **identity** | Users, password hashes, roles | Register, log in, resolve the current user; create a merchant account for the merchant module (`AccountRegistration`) |
| **merchant** | Merchant profile, owning user (`owner_user_id`, one store per account) and status (pending / active / suspended) | Merchant application (account + pending store in one transaction); admin activate/suspend (audited); "which merchants are active?" |
| **catalog** | Products and current prices | Merchant product management; public browsing (listed products of active merchants); price lookup for checkout |
| **cart** | Customer cart (one row per customer and product; prices are never stored, always read fresh) | Add/change quantity, remove, view grouped by merchant; remove purchased products after checkout |
| **checkout** | Only its idempotency keys (`checkout_idempotency_key`); no order or stock state | Place checkout; start first payment attempt; retry after definitive failure |
| **inventory** | Stock counters, reservations, inventory movements | Reserve all-or-nothing; consume; release exactly once; return stock exactly once; stock adjustments (never below reserved) |
| **order** | Customer order (payment-phase state, retry window, funding attempt, aggregate status) and merchant orders (decision, fulfilment, deadline) | Funding decision; expiry; activate merchant orders; accept / reject / deadline rejection / fulfilment progress / admin cancellation |
| **payment** | Payment attempts, provider webhook inbox, non-funding-capture alerts | Create attempt; handle callbacks; reconcile; escalate UNKNOWN; admin "request reconciliation" (admins cannot mark a payment failed) |
| **paymentsim** | The simulated provider's charges and pending webhooks (stands in for an external system) | Implements the `PaymentGateway` and `RefundGateway` ports; sends signed payment webhooks over HTTP. Nothing depends on it except through the port |
| **refund** | Refund obligations (unique per trigger), refund attempts, retry schedule | Create obligation; start attempt with capacity reserved; record outcome; retry with backoff; reconcile; escalate; admin retry |
| **audit** | Append-only admin action log | Record inside the caller's transaction; admin query |
| **helpdesk** | Sign-in passes for the support site, approved support actions (one row per approval) | Way in for the separate support application: read one customer's orders, cancel an accepted merchant order, retry a failed refund, request a payment check; prepared sample orders for its demo (`sample = true` on the order and its refunds, so administrators' lists and figures leave them out) |
| **ops** | Nothing (read-only) | Admin monitoring views: UNKNOWN payments, outstanding refund obligations, alerts, stuck workflows |

Deliberate choices:

- **Fulfilment lives in `order`.** The PRD makes acceptance, rejection, deadline rejection, admin cancellation and fulfilment progress compete on one merchant order. One state machine on one row is the only simple way to guarantee "goods never ship while being refunded".
- **No behaviour-owning admin module.** Admin is a role. Each admin action lives in the module that owns the state (suspend → merchant, cancel → order, reconcile → payment, retry → refund) under `/api/admin/**`.
- **`checkout` coordinates but owns no domain state.** Customer-order state belongs to `order`, so `checkout` cannot grow into a god module. Its only table is its idempotency key store. (Changed 2026-12-21: the first draft had a shared platform idempotency store; one table per use is simpler until a second use exists, and payment attempts will need their own key rules.)
- **No notification module in the MVP.** Customer notification policy is still open. Admin alerts are database records shown in the admin UI.

---

## 4. Module dependency rules

Dependencies point one way. Cycles are forbidden and checked by architecture tests (ArchUnit).

```
checkout ──► cart, catalog, merchant, inventory, order, payment
payment  ──► order (funding decision), refund (obligation for a non-funding capture), gateway port
order    ──► inventory (consume / return stock), refund (create obligation), merchant
refund   ──► its own RefundGateway port (refund.api), implemented by paymentsim
catalog  ──► merchant, inventory (create stock row with a product; show availability)
cart     ──► catalog (product snapshots), inventory (availability)
inventory──► merchant (resolve the caller's store)
helpdesk ──► order, payment, refund (their *Support APIs), identity, catalog, inventory (sample orders); nothing depends on it
everyone ──► identity (current user), audit, platform
```

- The merchant → user link lives in `merchant` (`merchant_merchant.owner_user_id`), not in `identity`: identity is depended on by every module, so it must not depend on `merchant`. (Changed from the first draft on 2026-12-21.)
- Implemented so far (2026-12-21): `checkout ──► cart, catalog, inventory, order, payment`; `order ──► inventory (reserve hand-over, consume, release), merchant (store names)`; `payment ──► order, refund, audit`; `paymentsim ──► payment.api` (implements the port). Merchant slice: `order ──► inventory (return stock), refund (obligation for a rejected or cancelled merchant order), audit (admin cancellation)`. Refunds slice: `refund ──► audit, common` only; the provider is reached through `refund.api.RefundGateway`, which `paymentsim` implements (so refund needs nothing from payment, and an ArchUnit rule forbids refund → payment/order). Until the outbox exists, a scheduled sweep (`RefundJob`, every 15 s) starts attempts for new obligations; Kafka will add an immediate trigger, and the sweep stays as the safety net. ArchUnit enforces that `order` never depends on `payment` and that nothing depends on `paymentsim`.
- `checkout` also orchestrates T2 (start/retry payment) at `POST /api/orders/{id}/payment-attempts`, with its own key table `checkout_payment_attempt_key`.
- No database foreign keys between modules' tables; references across modules are plain IDs, checked in code.
- `order` never calls `payment`. `payment` informs `order` of attempt changes through `order`'s API, and `order` keeps its own copy of the current attempt's status.
- A refund obligation stores the funding attempt ID and the amounts when it is created, so `refund` never queries `order` or `payment`.
- Modules talk through a small public API package (`<module>.api`). Everything else is package-private or under `<module>.internal`.
- Other modules' data is referenced **by ID only**: no JPA relationships across modules.
- Every table is prefixed with its owning module (`identity_user_account`, later `inventory_reservation`, ...), so ownership is visible in the schema. Library tables (`spring_session*`, Flyway's history table) are the only exceptions. All tables are created by Flyway migrations; Hibernate only validates.

---

## 5. Transaction boundaries

Each row is **one local PostgreSQL transaction**. "→ outbox" means an event row is written in the same transaction.

| # | Operation | Inside the transaction |
|---|---|---|
| T1 | Place checkout | Idempotency record; server-side pricing; reserve every item (all or none); create customer order + merchant orders with price snapshots; set no-attempt expiry time → outbox |
| T2 | Start attempt / retry | Idempotency record; lock customer order; reject if `EXPIRED`, or an attempt is in progress or UNKNOWN; retry re-reserves all items; create attempt (in progress). **Provider call happens after commit.** |
| T3 | Provider callback or result | Insert into webhook inbox (duplicates rejected by unique key); transition attempt; then **funding capture**: lock customer order, mark funded, consume reservation, activate merchant orders with snapshotted deadlines → outbox; or **non-funding capture**: create refund obligation, create alert, release any reservation still attached; or **definitive failure**: release reservation, open 15-minute retry window |
| T4 | Expiry job (one order) | Lock customer order; re-check condition; expire; release reservation; mark unfunded merchant orders terminal → outbox |
| T5 | Merchant-order transition | Lock customer order, then merchant order (same order as T3; the customer order lock also keeps its derived status correct when two merchants act at once); transition; for rejection, deadline rejection or admin cancellation: return stock, create refund obligation, audit record if admin → outbox |
| T6 | Refund attempt start | Lock obligation, then the captured payment's row in `refund_capacity`; check no attempt in progress or UNKNOWN; reserve capacity; create attempt. **Provider call happens after commit.** |
| T7 | Refund outcome / reconciliation | Transition attempt; close obligation, or release capacity and schedule retry, or escalate → outbox |

### External calls are never inside a transaction

Payment and refund provider calls follow the same three steps:

1. **Commit intent:** create the attempt (and reservation or refund capacity).
2. **Call the provider** outside any transaction, using the attempt ID as the provider's idempotency key.
3. **Commit outcome** in a new transaction.

If the process crashes between steps, a durable in-progress attempt remains. Reconciliation later moves it to a definitive outcome or to UNKNOWN. This is how the PRD's UNKNOWN rule is implemented, and why no distributed transaction is needed.

### Serialization points (first committed transition wins)

| Race | Row every competing operation locks |
|---|---|
| Attempt start / retry vs. expiry vs. funding decision | Customer order |
| Merchant decision, fulfilment, deadline rejection, admin cancellation | Merchant order |
| Refund attempts on one obligation; payment-level refund limit | Refund obligation + funding payment attempt |
| Stock changes | Inventory row per product |

Competing operations take `SELECT … FOR UPDATE` on the serialization row, re-check state after acquiring the lock, and the loser returns `409 Conflict` with no side effects. Rows are always locked in a fixed order (for multi-product reservations: ascending product ID) to avoid deadlocks. Database `CHECK` and `UNIQUE` constraints back up every invariant in case application code is wrong.

---

## 6. Events and Kafka

**Kafka carries facts after commit. It is never in the middle of a transition that protects an invariant.** Those transitions are the synchronous in-process transactions in §5.

- **Outbox:** domain events are inserted into an `outbox_event` table in the business transaction. A relay polls unpublished rows, publishes to Kafka, and marks them published. Delivery is at-least-once.
- **Consumers:** each consumer records `(consumer_name, event_id)` in a processed-event table in the same transaction as its own database changes, so redelivery has no effect.
- **What consumes events in the MVP:** the refund executor (immediate trigger to start a refund attempt; a scheduler sweep is the safety net) and operational projections. Notifications can be added later as another consumer.
- **Envelope:** `eventId` (UUID), `eventType`, `schemaVersion`, `aggregateType`, `aggregateId`, `occurredAt`, `payload`.
- **Topics:** one per owning aggregate (for example `order.customer-order.v1`), keyed by aggregate ID so events for one order stay in order.
- **Schema evolution:** JSON, additive changes only, consumers ignore unknown fields. A breaking change gets a new `schemaVersion` (or a new topic). No schema registry in the MVP.
- **Not used:** Kafka transactions / exactly-once. They do not cover PostgreSQL; the idempotent consumer does.

**Implemented 2026-12-21 (outbox slice):**
- Module `outbox`: `Outbox.append` (mandatory transaction), `ProcessedEvents.firstTime` and `EventEnvelope` in `outbox.api`; tables `outbox_event`, `outbox_processed_event`, `outbox_dead_letter` (V22). ArchUnit: the outbox knows no business module.
- **Relay** (`OutboxRelay`, every 1 s): one instance at a time via `pg_try_advisory_xact_lock`; rows in insertion order, keyed by aggregate ID; a failed row holds back only later rows of the same aggregate and retries with backoff (1 s doubling, cap 1 min); producer `acks=all`, idempotent, bounded timeouts. Published rows are deleted after 7 days.
- **Topics:** `order.customer-order.v1` (ORDER_PAID, ORDER_EXPIRED, MERCHANT_ORDER_ACCEPTED/REJECTED/SHIPPED/DELIVERED/CANCELLED) and `refund.obligation.v1` (REFUND_OBLIGATION_OPENED, REFUND_ATTEMPT_FAILED, REFUND_SUCCEEDED, REFUND_ESCALATED), 3 partitions each, created at start-up by their owning modules, plus `<topic>.DLT`. Payment events are not published yet: no consumer needs them.
- **Consumers:** `refund-executor` (starts the refund attempt in the same transaction that records the event as processed) and `ops-order-activity` (module `ops`, an admin timeline per order, V23; nothing may depend on `ops`). On failure: 3 retries with exponential backoff, then `<topic>.DLT` (named explicitly: Spring Kafka 4's default suffix is `-dlt`); malformed envelopes skip the retries. `DeadLetterRecorder` copies dead letters into the database.
- **Visibility:** `/api/admin/events` and metrics `outbox_backlog`, `outbox_oldest_unpublished_seconds`, `events_dead_letters`.
- **Deferred:** a `correlationId` in the envelope (it would arrive with the request IDs in §9); replaying dead letters (admins can see them, not resend them).

---

## 7. Reliability

### Retries

| Kind | Where it lives |
|---|---|
| Refund attempt retries (minutes to hours) | Database: `next_attempt_at`, attempt count, exponential backoff with jitter, configurable bound. A scheduler picks up due rows. |
| Calls to the provider | Tried once, never in a loop in memory. Without an answer the attempt becomes UNKNOWN, and a scheduled job asks for its status |
| Kafka consumer failures | Short backoff, then dead-letter topic, which is counted and shown to admins |
| Outbox relay | Retries indefinitely; backlog size and age are metrics |

Payment attempts are not retried by the system: a new attempt is a customer action (PRD).

### Scheduled jobs

No-attempt expiry (15 min) · retry-window expiry (15 min, only if no retry attempt started) · merchant response deadline (24 h default, snapshotted per order) · payment reconciliation and escalation · refund retry, reconciliation and escalation · outbox relay.

Jobs read absolute due timestamps stored on the owning rows and process **one aggregate per transaction** through the same command code the API uses. They list the IDs that are due without a lock, then lock each row with `FOR UPDATE` and check again that it is still due. Two app instances can therefore find the same row, but only the first changes it; the second waits for the lock and then does nothing. `SKIP LOCKED` would share the work between instances instead of making one wait. It isn't used, because with one instance there is nothing to share. The outbox relay is the exception: order matters there, so an advisory lock lets only one instance publish at a time (§6). Time comes from an injected `java.time.Clock` so deadlines are testable.

### Crash recovery

Every state change is committed before any external call. Anything left in progress past a threshold is picked up by reconciliation. The outbox guarantees committed events are eventually published.

---

## 8. Security

- **Authentication:** Spring Security with server-side sessions stored in PostgreSQL (Spring Session JDBC), session cookie `HttpOnly`, `Secure`, `SameSite=Lax`, CSRF protection for state-changing requests. Sessions survive redeploys. Passwords hashed with BCrypt.
- **Roles:** `CUSTOMER`, `MERCHANT` (linked to one merchant), `ADMIN` (single tier, per PRD).
- **Resource-level authorization:** every query is scoped by the owner (customer ID or merchant ID). Another user's resource returns **404**, not 403, so existence is not revealed.
- **Webhooks:** separate security filter chain; no user session; signature verified over the raw request body before anything is parsed or stored. Implemented: HMAC-SHA256 over `timestamp.body`, constant-time comparison, 5-minute timestamp tolerance; the secret is `app.payments.webhook-secret`, or a random per-process secret for the in-process simulator.
- **Support application:** a separate program, not a person, so it has its own filter chain for `/api/internal/support/**` and sends a long random token instead of a session. The token opens only these paths, and the web container answers 404 for `/api/internal`, so they are reachable only over the private `marketplace-support` Docker network. Every path names the customer, and every order is looked up as that customer's. The two changes it can make need an approval ID: `helpdesk_action` has it as primary key and is written in the change's transaction, so a repeated request changes nothing. Without the settings, all of it is switched off.
- **Sign-in to the support site:** "Get help" creates a random pass (valid two minutes, for one use, stored only as a hash). It travels behind the `#` of the address, which browsers don't send to servers. The shared demo customer gets no pass, because its visitors would read each other's conversations.
- **Same origin:** the SPA and API are served from one origin through Caddy, which avoids CORS and cross-site cookie problems. Other projects run on sibling subdomains, and a browser sends the session cookie along with their requests too, so the edge proxy refuses state-changing requests that come from a sibling (`Sec-Fetch-Site: same-site`).
- **Secrets:** environment variables only, never committed.

---

## 9. Observability

- Micrometer metrics via Actuator: the framework's own, plus outbox backlog, age of the oldest unpublished event, and dead-letter count (§6).
- UNKNOWN payments, outstanding refunds and everything that needs attention are figures on the admin dashboard, not metrics.
- Actuator health endpoint for deploy checks.
- Logs are Spring Boot's plain text lines, read with `docker compose logs`.
- **Not built yet:** a correlation ID per request in logs and events, structured JSON logs, and alerts. Prometheus/Grafana are optional, not part of the MVP.

**Implemented 2026-12-21 (admin dashboard and demo slice):**
- **Dashboard:** `GET /api/admin/dashboard` in module `ops`, read-only and owning no data. It asks each module through a small read-only API: `order.api.OrderStatistics` (paid orders and value per day for 14 days, grouped by the calendar day in `Asia/Kolkata`, plus customer and merchant orders by status), `MerchantDirectory.countByStatus`, `payment.api.PaymentMonitoring`, `refund.api.RefundMonitoring` and `outbox.api.EventPipeline`. Paid value counts on the day the payment was captured, before refunds. Orders prepared for the support demo don't count.
- **Product photos:** `catalog_product.image_key` (V24) holds a key from a fixed library (`ProductImages`, served by the frontend as `/product-images/<key>.webp`), never a URL, so merchants can't make customers' browsers load third-party addresses. Unknown keys are 400.
- **Demo sign-in:** `app.demo.customer-email` / `merchant-email` name two shared accounts; `POST /api/auth/demo-login {role}` signs in as one without a password (same session-fixation handling as login, CSRF required). ADMIN is never offered, and an email whose account has another role is ignored. The shared demo store may change price, listing, stock and orders, but not product names, descriptions or photos, and may not add products (403), because every visitor sees them.
- **Demo data:** `infrastructure/demo-data/seed_demo.py` creates stores, products, customers and orders through the public API only (see DEPLOYMENT.md).

---

## 10. Testing strategy

- **Unit tests** for state machines and pure rules (Money, limits, aggregate status).
- **Integration tests with Testcontainers** (real PostgreSQL and Kafka) for transactions, locking, constraints, outbox and consumers.
- **Concurrency tests** for every race in §5: last unit of stock, expiry vs. attempt start, accept vs. deadline, cancellation vs. fulfilment, concurrent refund attempts.
- **Scenario tests** driven by the payment simulator: timeout, late capture, duplicate and out-of-order callbacks, definitive failure, refund UNKNOWN.
- **Architecture tests** (ArchUnit) for module dependency rules.

Every PRD acceptance criterion maps to at least one automated test.

---

## 11. Deployment

- **Local:** Docker Compose runs PostgreSQL and Kafka; the app runs from the IDE or Maven.
- **Production (demo):** one small ARM (aarch64) Linux VM running Docker Compose, shared with other demo projects:

  ```
  Internet ──443──▶ edge Caddy (HTTPS, one block per hostname)       /srv/edge
                        │  "edge" Docker network
                        ▼
                    web: Caddy + built SPA ──/api──▶ backend ──▶ PostgreSQL
                                                         └──────▶ Kafka (KRaft)
                    └──────────── "internal" network, project-only ─────────┘   /srv/merchant-commerce
  ```

  Only the edge Caddy publishes host ports (80/443); everything else is reachable only on Docker networks, because Docker's published ports bypass the host firewall. HTTPS ends at the edge; the web container trusts its `X-Forwarded-*` headers so the backend knows the original request was HTTPS (secure cookies). The edge drops any `X-Forwarded-*` headers a visitor sends and sets its own. Every container has a memory limit; the JVM sizes its heap from it.
- **CI/CD:** GitHub Actions runs tests on every push. On `main`, it then builds ARM images natively on an ARM runner, pushes them to GitHub Container Registry tagged with the commit SHA, copies the compose file to the server over SSH, runs `deploy.sh <sha>` there (pull, restart) and smoke-tests `/actuator/health` over HTTPS. Rollback = `deploy.sh <older-sha>` on the server. Runbook: [DEPLOYMENT.md](../operations/DEPLOYMENT.md).
- **Payment provider:** a built-in simulator adapter behind the `PaymentGateway` port, with an admin-visible control panel to trigger timeouts, late captures and duplicate callbacks. A real provider can be added behind the same port later.

---

## 12. Future evolution

Extract a module into its own service only for a concrete reason:

- **payment**, to isolate payment-card compliance scope or provider integrations;
- **catalog**, if read traffic or search needs scale independently;
- a module owned by a separate team needing its own release cadence.

What keeps extraction possible: one owner per table, cross-module references by ID only, events with explicit contracts, and module APIs instead of shared entities.

Deliberately avoided: event sourcing, a separate CQRS read database, saga or workflow engines, Kafka Streams, a schema registry, Redis, Elasticsearch, Kubernetes.

---

## 13. Decisions

| # | Decision | Status |
|---|---|---|
| D1 | Modular monolith, one PostgreSQL database | Approved (project direction) |
| D2 | Kafka only after commit, via transactional outbox; never inside invariant-protecting transitions | Approved |
| D3 | Fulfilment is part of the `order` module; no behaviour-owning admin module; notification deferred | Approved |
| D4 | Provider calls outside transactions: commit intent → call → commit outcome | Approved |
| D5 | Pessimistic row locks on the serialization rows in §5, fixed lock order, DB constraints as backstop | Approved |
| D6 | Server-side sessions in PostgreSQL (Spring Session JDBC), CSRF on, same-origin SPA via Caddy | Approved |
| D7 | UUID primary keys for aggregates and events (generated in the application) | Approved |
| D8 | Money as `BIGINT` paise (INR minor units); `Money` value type in the shared kernel | Approved |
| D9 | Single Maven project, packages per module, ArchUnit-enforced dependency rules | Approved |
| D10 | Payment simulator adapter for the MVP behind a `PaymentGateway` port | Approved (provider is PRD open question 4) |
| D11 | Reservation is its own record (ACTIVE → CONSUMED / RELEASED) linked to the checkout and the attempt it backs | Approved |
| D12 | Exact table designs, event payloads, fulfilment states, customer-order status for the open combination | *Deferred* to the slice that needs them (fulfilment states and one status combination wait on PRD open questions 6 and 7) |

---

## 14. Build order

1. Skeleton: build, local infrastructure, database migrations, authentication with three roles, CI.
2. Deploy the skeleton.
3. Catalog, cart, checkout with atomic reservation and idempotency.
4. Payment simulator, attempts, webhooks, funding decision, UNKNOWN and reconciliation.
5. Merchant decisions and fulfilment, expiry and deadline jobs.
6. Refunds; outbox relay and Kafka consumers.
7. Admin monitoring, simulator panel, demo data. (Dashboard, demo data and demo sign-in done 2026-12-21; the simulator panel is not built.)
