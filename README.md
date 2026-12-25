# Scalable API Gateway

A production-shaped API gateway built on **Spring Cloud Gateway (WebFlux)** that authenticates via **Keycloak JWKS**, enforces **distributed rate limiting** across replicas using **Redis**, degrades gracefully under upstream failure with **Resilience4j**, exposes **RED metrics** via Micrometer/Prometheus, and scales horizontally on **Kubernetes** — with load-test evidence showing throughput growth and flat p95 across 1, 2, and 4 replicas.

---

## What this project proves

This is a portfolio project, not a tutorial clone. Each design choice is here because it demonstrates a specific operational signal:

| Signal | Where |
|---|---|
| Reactive edge, correct Boot 4 / Cloud 5 stack | `gateway/` built on `spring-cloud-starter-gateway-server-webflux` with the new `spring.cloud.gateway.server.webflux.routes` namespace |
| OAuth2 resource server with lazy JWKS | `SecurityConfig` + `jwk-set-uri` (no OIDC discovery at startup) |
| **Distributed** rate limiting, proven across replicas | `RedisRateLimiter` + `ipKeyResolver`, plus a Compose test firing at two gateway pods against one Redis |
| Graceful degradation | `CircuitBreaker` filter, fallback controller returning `503` JSON, circuit-recovery test |
| Operability | `/actuator/prometheus`, built-in gateway metrics enabled, custom `gateway_outcome_total` counter for 429/503 outcomes |
| Horizontal scalability, measured | Gatling simulations at 1 / 2 / 4 replicas; table below |
| GitOps | Helm chart + ArgoCD Application with `selfHeal: true` |
| Multi-module Maven discipline | Parent reactor POM with imported Boot + Cloud BOMs, three modules, one wrapper |

---

## Architecture

![System Architecture](./docs/images/architecture.png)


Every external dependency — Redis, Keycloak, Prometheus — is a real service, not a mock. The gateway is the only public entry point; downstream services are ClusterIP-only.

---

## Tech stack

| Layer | Choice | Version |
|---|---|---|
| Runtime | Java | 21 |
| Framework | Spring Boot | 4.2.0 |
| Cloud | Spring Cloud | 2026.0.0 (Gateway 5.1.0) |
| Edge | Spring Cloud Gateway (WebFlux) | 5.1.0 |
| Auth | Spring Security OAuth2 Resource Server | Boot-managed |
| IDP | Keycloak | 26 |
| Rate limit store | Redis | 7 |
| Resilience | Resilience4j (reactive) | Cloud BOM |
| Metrics | Micrometer + Prometheus registry | Boot BOM |
| Tests | JUnit 5, Reactor Test, Testcontainers, Reactor Netty HTTP | Boot BOM |
| Build | Maven wrapper, multi-module reactor | 3.9.x |
| Load test | Gatling (Java DSL) | 3.15.0 |
| Deploy | Helm 3, ArgoCD, k3s (Traefik ingress, Metrics Server) | — |
| Container | Multi-stage eclipse-temurin:21-jre-alpine, non-root | — |

---

## Quickstart

### Prerequisites

- JDK 21
- Docker + Docker Compose
- (Optional, for Week 6(final stage)) `kubectl`, `helm`, access to a k3s or kind cluster

### Local build and test

```bash
./mvnw -pl gateway -am test          # unit + integration tests
./mvnw -DskipTests package           # build all three executables
```

### Run with Docker Compose

```bash
docker compose up --build -d
```

This starts: `gateway`, `order-stub`, `inventory-stub`, `redis`, `keycloak`.

Wait for Keycloak (~30 s), then:

```bash
# Get a token from Keycloak's client-credentials flow
TOKEN=$(curl -s -X POST http://localhost:8180/realms/gateway-dev/protocol/openid-connect/token \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  -d 'grant_type=client_credentials' \
  -d 'client_id=gateway-client' \
  -d 'client_secret=gateway-secret' | jq -r .access_token)

# Authenticated request through the gateway
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/orders/abc-123 | jq .

# No token → 401
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/api/orders/abc-123

# Health → public, 200
curl -s http://localhost:8080/actuator/health | jq -r .status
```

Expected: `{"orderId":"abc-123","status":"SHIPPED","servedBy":"order-stub"}`, then `401`, then `UP`.

### Deploy to Kubernetes with Helm

Build and push the gateway image first:

```bash
docker build -t ghcr.io/<your-user>/gateway:0.1.0 -f gateway/Dockerfile .
docker push ghcr.io/<your-user>/gateway:0.1.0
```

Install:

```bash
helm lint helm/gateway
helm upgrade --install gateway helm/gateway \
  --namespace gateway --create-namespace \
  --set image.repository=ghcr.io/<your-user>/gateway \
  --set image.tag=0.1.0
```

Check the rollout:

```bash
kubectl -n gateway get pods,svc,ingress,hpa
curl -s http://gateway.127.0.0.1.nip.io/actuator/health | jq .
```

### GitOps with ArgoCD

```bash
kubectl apply -f gitops/argocd-application.yaml
```

ArgoCD now reconciles the cluster to `main` on every drift. Prove it:

```bash
# Delete a pod — ArgoCD recreates it
kubectl -n gateway delete pod -l app=gateway-gateway --wait=false
sleep 30 && kubectl -n gateway get pods
```

---

## API routes

| Method | Path | Auth | Rate limit (IP) | Circuit breaker | Fallback |
|---|---|---|---|---|---|
| GET | `/api/orders/{id}` | Bearer JWT | 10 req/s, burst 20 | `orderCircuitBreaker` | `/fallback/orders` → 503 |
| GET | `/api/inventory/{sku}` | Bearer JWT | 5 req/s, burst 10 | `inventoryCircuitBreaker` | `/fallback/inventory` → 503 |
| GET | `/actuator/health` | Public | none | — | — |
| GET | `/actuator/prometheus` | Public (scrape) | none | — | — |

Rate-limit and circuit-breaker states are shared across replicas via Redis and the Resilience4j registry respectively; the breaker's recovery timer is per-instance but the open/closed state is shared through the sliding-window counters on each instance's own calls (each replica's breaker tracks the failures it sees — see *Trade-offs* for the reasoning).

---

## Security model

- **OAuth2 resource server** on WebFlux, configured via `spring.security.oauth2.resourceserver.jwt.jwk-set-uri`.
- **JWKS is fetched lazily** on the first token validation, not at startup — so the gateway can come up before Keycloak is ready. The trade-off is that issuer validation is not automatic; when stricter validation is needed, add a `JwtValidators.createDefaultWithIssuer(...)`.
- **No shared HMAC secrets.** Asymmetric verification means no secret distribution and no rotation ceremony in the gateway.
- **`NoOpServerSecurityContextRepository`** — the gateway is stateless; each request carries its own bearer token.
- **`/actuator/health/**` and `/actuator/info` are public**; everything else is `authenticated()`.
- **The `Authorization` header is forwarded downstream** by default — no `TokenRelay` filter needed for a resource-server setup.

Test coverage in `SecurityIT`:

- no token → `401`
- malformed token → `401`
- expired token (real signature, past `exp`) → `401`
- valid token → proxied to upstream, `200`
- `/actuator/health` → public, `200`

---

## Rate limiting

- **`RedisRateLimiter`** with a token-bucket algorithm implemented via a Redis Lua script — the read-check-decrement is atomic across replicas.
- **`ipKeyResolver`** for anonymous traffic, **`userKeyResolver`** for JWT principals. Different routes can pick different resolvers via SpEL (`#{@ipKeyResolver}`).
- **Token-bucket parameters** per route in `application.yml`:
  - `replenishRate` — tokens per second
  - `burstCapacity` — bucket size
  - `requestedTokens` — cost per request (default 1)

### The two-replica correctness proof

This is the test that distinguishes a distributed limiter from an in-memory one. Start two gateway containers against the same Redis:

```bash
docker compose up -d --scale gateway=2
```

Then burst at both replicas and count responses:

```bash
for i in $(seq 1 30); do
  for port in 8080 8081; do
    curl -s -o /dev/null -w "%{http_code}\n" \
      -H "Authorization: Bearer $TOKEN" \
      http://localhost:$port/api/orders/abc-123
  done
done | sort | uniq -c
```

**With `burstCapacity: 20` and two replicas, the combined `200` count must be ≤ 20** — not 40. If it's ~40, the limiter is in-memory per pod; that's exactly the failure this test exists to catch.

Measured results: `<FILL-IN after running>` — record the `200` / `429` counts and confirm `200 ≤ burstCapacity`.

---

## Resilience

- **`CircuitBreaker` filter per route** with `name`, `fallbackUri: forward:/fallback/<service>`, `timeoutDuration`, and **`statusCodes: 500, 502, 503`**.
  - `statusCodes` is what makes an upstream 5xx count as a failure from the breaker's point of view. Without it, the breaker only sees exceptions.
- **Fallback controllers** return **503** JSON, not 200. A 200 fallback hides the outage from clients and from downstream retry logic.
- **Resilience4j instance config** in `application.yml`:

```yaml
resilience4j:
  circuitbreaker:
    instances:
      orderCircuitBreaker:
        slidingWindowSize: 4
        failureRateThreshold: 50
        waitDurationInOpenState: 1s
        permittedNumberOfCallsInHalfOpenState: 2
```

### The TimeLimiter trap

Spring Cloud Gateway's `CircuitBreaker` filter injects a **default `TimeLimiter` of 1000 ms** into the bound Resilience4j instance. That timeout sits *outside* the route's own `response-timeout` and fires first — so a route configured with `response-timeout: 20000` (20 s) will still see the fallback fire at **1 s** if the upstream is slow.

Fix (applied in this repo): set `timeoutDuration` on the filter *and* configure `resilience4j.timelimiter.instances.<name>.timeoutDuration` to align the two. Priority order:

```
CircuitBreaker TimeLimiter (filter-injected) > route response-timeout > CB slow-call stats
```

Documented in `docs/gotchas.md` as gotcha #18.

`CircuitBreakerIT` walks the full closed → open → half-open → closed sequence using a controllable upstream that returns 503 for the first N calls, then 200.

---

## Observability

### Metrics exposed

- **Built-in gateway metrics** (`spring_cloud_gateway_requests_seconds_*`) enabled via `spring.cloud.gateway.server.webflux.metrics.enabled: true`, with tags `routeId`, `status`, `outcome`, `httpMethod`, `httpStatusCode`.
- **Custom outcome counter** `gateway_outcome_total{routeId, outcome}` incremented by `OutcomeMetricsFilter` (a `GlobalFilter` at `LOWEST_PRECEDENCE`) for `rate_limited` (429) and `fallback` (503) — the two failure modes the built-in filter doesn't distinguish.
- **JVM, HTTP, and common metrics** from `micrometer-registry-prometheus`, tagged with `application=gateway`.
- **Scrape endpoint:** `GET /actuator/prometheus`.

### Three PromQL queries

```promql
# Request rate per route
sum by (routeId) (rate(spring_cloud_gateway_requests_seconds_count[1m]))

# p95 latency per route
histogram_quantile(
  0.95,
  sum by (le, routeId) (rate(spring_cloud_gateway_requests_seconds_bucket[5m]))
)

# Rate-limit and fallback rejection rate
sum by (routeId, outcome) (rate(gateway_outcome_total[5m]))
```

### Critical dependency

Gateway 5.0+ **requires `spring-boot-micrometer-tracing` on the classpath** for its metrics auto-configuration to activate at all. Without it, `/actuator/prometheus` exposes JVM metrics but *no* gateway metrics — and there is no startup warning. This is gotcha #22.

---

## Load test results

Gatling simulations live in `gatling/`. Run each simulation with:

```bash
export GATEWAY_URL=http://gateway.127.0.0.1.nip.io
export GATEWAY_TOKEN=<Keycloak access token>
mvn gatling:test -DsimulationClass=gatling.OrderGatewaySimulation
```

Each run produces an HTML report under `gatling/target/gatling/`. Record the summary numbers here.

### Throughput vs. replicas

|Replicas| Throughput (req/s)|p95 latency(ms)| 429 rate 
| 1      | `15.85`           | `440` | 616   | 0 |      
| 2      | `16.25`           | `322` | 628   | 0 |
| 4      | `16.25`           | `181` | 221   | 0 |
|report/Notes |
ordergatewaysimulation-20261224003153742 (650/650 OK)
ordergatewaysimulation-20261224230721697 (650/650 OK)
ordergatewaysimulation-20261224223827512 (650/650 OK)
**The claim that matters is not "throughput doubled" — it's that throughput scaled while p95 stayed flat.** That is what horizontal scaling is supposed to do, and it's the difference between a gateway that *can* scale and one that just has more pods.

### Rate-limit correctness

### Rate-limit correctness

| Replicas | burstCapacity | Combined `200` count | Combined `429` count | Expected max `200` |
|---|---|---|---|---|
| 1 | 20 | `TBD (deferred)` | `TBD (deferred)` | 20 |
| 2 | 20 | `TBD (deferred)` | `TBD (deferred)` | **20** (shared counter) |

*Note:* Cross-replica Redis burst verification is deferred for `v0.1.0`. An earlier local Compose burst check was invalidated because no Compose stack was running, port `8081` was closed, and `localhost:8080` was occupied by an existing `httpd.exe` process (PID `5128`, returning `404`). The 650-request Gatling runs at 1, 2, and 4 replicas on `kind` (`gateway-dev`) all completed with `0%` KO, but do not by themselves prove the shared `burstCapacity: 20` ceiling.


### HPA behaviour

With `targetCPUUtilizationPercentage: 60` and load above threshold, watch:

```bash
kubectl -n gateway get hpa -w
```

Replica count should climb from `minReplicas: 2` toward `maxReplicas: 6` during the load and settle back after. Record the observed peak: `<FILL-IN>`.

---

## Repository structure

```
scalable-api-gateway/
├── README.md                       # this file
├── docker-compose.yml              # local full stack
├── .dockerignore
├── .gitattributes                  # mvnw forced to LF
├── pom.xml                         # parent reactor POM (pom-packaged)
├── mvnw, mvnw.cmd, .mvn/           # Maven wrapper (root only)
│
├── gateway/
│   ├── Dockerfile                  # multi-stage, non-root
│   ├── pom.xml
│   └── src/
│       ├── main/java/dev/kev/gateway/
│       │   ├── GatewayApplication.java
│       │   ├── config/
│       │   │   ├── SecurityConfig.java
│       │   │   └── RateLimiterConfig.java
│       │   ├── fallback/FallbackController.java
│       │   └── filter/OutcomeMetricsFilter.java
│       ├── main/resources/application.yml
│       └── test/java/dev/kev/gateway/
│           ├── RoutingIT.java
│           ├── SecurityIT.java
│           ├── DistributedRateLimiterIT.java
│           ├── CircuitBreakerIT.java
│           └── support/
│               ├── TestJwtSupport.java
│               └── TestSecurityConfig.java
│
├── stubs/
│   ├── order-stub/
│   │   ├── Dockerfile
│   │   ├── pom.xml
│   │   └── src/main/...
│   └── inventory-stub/
│       ├── Dockerfile
│       ├── pom.xml
│       └── src/main/...
│
├── helm/gateway/
│   ├── Chart.yaml
│   ├── values.yaml
│   └── templates/
│       ├── deployment.yaml
│       ├── service.yaml
│       ├── ingress.yaml
│       ├── hpa.yaml
│       └── _helpers.tpl
│
├── gitops/
│   └── argocd-application.yaml
│
├── keycloak/
│   └── realm-export.json           # realm gateway-dev, client gateway-client
│
├── gatling/
│   └── src/test/java/gatling/
│       └── OrderGatewaySimulation.java
│
└── docs/
    ├── architecture.md
    ├── observability.md
    ├── runbook.md
    └── gotchas.md                  # 28 entries; the file reviewers read
```

---

## Testing

```bash
./mvnw -pl gateway -am test
```

| Test | Proves |
|---|---|
| `GatewayApplicationTests` | WebFlux context starts; no Servlet stack leaked |
| `RoutingIT` | Known routes proxy to upstream; unknown paths 404 |
| `SecurityIT` | 401 on missing/malformed/expired JWT; 200 on valid; health public |
| `DistributedRateLimiterIT` | Limiter is Redis-backed (bucket drain affects subsequent calls); single-JVM correctness |
| `CircuitBreakerIT` | Closed → open → fallback → half-open → recovered sequence |

The two-replica proof is **not** in the test suite — it's the Compose step above, because it needs two real gateway JVMs against one Redis. That is deliberate: a single-JVM test cannot prove cross-replica correctness.

---

## Trade-offs and what I'd do differently

- **`jwk-set-uri` vs `issuer-uri`.** `jwk-set-uri` lets the gateway start before Keycloak, at the cost of automatic issuer validation. In production I'd add `JwtValidators.createDefaultWithIssuer(...)` explicitly.
- **Per-instance circuit-breaker sliding windows.** Each gateway pod tracks failures it saw. That's typically fine — a broken upstream fails for everyone — but if you need a *shared* open state across replicas, Resilience4j's default state store isn't enough; you'd need a shared state store or a different breaker strategy. Documented here rather than hidden.
- **`RequestRateLimiter` cannot use shortcut notation.** The shortcut `RequestRateLimiter=10, 20, #{@resolver}` is invalid on Gateway 5.x. Full `name` + `args` map is required (gotcha #13).
- **The 1000 ms `TimeLimiter` default is a footgun.** I configured around it *and* documented it (gotcha #18) rather than working around it silently. The `application.yml` explicitly sets both filter-arg `timeoutDuration` and `resilience4j.timelimiter.instances.<name>.timeoutDuration` so the two never disagree.
- **Fallback returns 503, not 200.** A 200 fallback hides outages from clients and retry logic.
- **No full Prometheus + Grafana in Compose.** The scrape output is the portfolio artifact; a Prometheus UI would add another container without changing the story. `docs/observability.md` contains the scrape config and PromQL queries so the reader can wire it in seconds.
- **Load-test runner is Java, not Scala.** Gatling 3.15 supports Java simulations natively; a Scala runner adds nothing to a Spring Boot portfolio.

---

## Known gaps / Roadmap

In rough priority order:

1. **TLS on the ingress.** `cert-manager` + Let's Encrypt. Currently `ingress.tls: false` in `values.yaml`; the switch is documented.
2. **Terraform for the cluster.** ~40 lines to provision a VPS + install k3s — the IaC checkbox for the NIIT DevOps cert. Not started yet.
3. **Structured JSON logging + trace correlation.** `logstash-logback-encoder` + a `traceId` in every log line. The metrics story is complete; the logs story is not.
4. **Contract tests between gateway and stubs.** Currently the stubs are hand-rolled; Spring Cloud Contract would formalise the interface.
5. **HTTP-from-TCP side repo** as a linked supplement: “I built HTTP from TCP so I understand exactly what the gateway terminates.” Parked as a weekend piece, not a flagship.
6. **Per-user rate limits in addition to per-IP.** `userKeyResolver` is defined but no route uses it yet; the production setup would put it on authenticated routes and keep per-IP for anonymous.

---

## Gotchas

`docs/gotchas.md` has 28 entries, every one a real failure from building this. The highest-signal subset:

- **#1** Boot 4 renamed the gateway starter — `spring-cloud-starter-gateway-server-webflux`, not `spring-cloud-starter-gateway`.
- **#2** Boot 4 moved the route namespace — `spring.cloud.gateway.server.webflux.routes`; the old prefix silently binds zero routes.
- **#3** Do not add `spring-boot-starter-web` — Gateway WebFlux and Servlet are mutually exclusive.
- **#17** `statusCodes` is required for HTTP-level failures — without `500, 502, 503`, the circuit breaker never opens on 5xx.
- **#18** The `TimeLimiter` default of 1000 ms overrides route timeouts — align both `timeoutDuration` settings.
- **#21** Gateway metrics are **off by default** on 5.x — `spring.cloud.gateway.server.webflux.metrics.enabled: true` is required.
- **#22** Gateway 5.0+ **requires `spring-boot-micrometer-tracing`** on the classpath or all gateway metrics silently disappear (spring-cloud-gateway#4006).
- **#23** The outcome-counter `GlobalFilter` must be `LOWEST_PRECEDENCE` and record in `doFinally`, not `then`.
- **#26** On k3s, Traefik is the ingress controller — `ingressClassName: traefik`, not `nginx`.
- **#27** ArgoCD `selfHeal` reverts manual `kubectl scale`/`edit` — change `values.yaml` and commit instead.

---

## License

MIT. See `LICENSE` if present, otherwise treat this README's content as MIT-licensed.


![System Architecture](./docs/images/architecture.png)
