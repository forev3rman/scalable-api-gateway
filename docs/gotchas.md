
## 1. Boot 4 renamed the Gateway starter
`spring-cloud-starter-gateway` doesn't resolve on Boot 4.2 / Cloud 2026.0.0.
Use `spring-cloud-starter-gateway-server-webflux` (5.1.0).

## 2. Boot 4 moved the route config namespace
Routes bind under `spring.cloud.gateway.server.webflux.routes`.
The old `spring.cloud.gateway.routes` silently binds zero routes — every
request 404s with no startup error. Symptom: green build, empty gateway.

## 3. Don't add spring-boot-starter-web
Gateway is WebFlux/Netty; Servlet starter breaks startup with
"Spring MVC found on classpath, which is incompatible with Spring Cloud Gateway."
`dependency:tree | grep starter-web` must return empty.

## 4. HV000271 @Valid-on-container warning is library-internal
Gateway 5.1.0's own `RouteDefinition` validation triggers it. Not fixable
from application code. Ignore.

## 5. Relative path from stub to reactor parent
Stub POMs sit two levels deep → `<relativePath>../../pom.xml</relativePath>`.
Gateway sits one level deep → `../pom.xml`.
Wrong depth = "Non-resolvable parent POM" with a confusing version-mismatch message.

## 6. Windows CRLF breaks mvnw inside Linux containers
Git's autocrlf can leave CRLF in mvnw, which fails in Alpine with
"bad interpreter". Two mitigations applied:
- `.gitattributes` forces mvnw and *.sh to LF
- Dockerfile runs `sed -i 's/\r$//' mvnw` before invoking it

## 7. depends_on does not wait for readiness
Docker Compose's depends_on only waits for container *start*, not
application *ready*. First curl after `up` may hit 503. Either retry,
or add a healthcheck with condition: service_healthy.

## 8. Boot 4 renamed the OAuth2 resource-server starter
`spring-boot-starter-oauth2-resource-server` is deprecated on Boot 4.
Use `spring-boot-starter-security-oauth2-resource-server`
(and `...-test` for tests). Versions come from the Boot BOM.

## 9. Spring Security 7 requires lambda DSL
`.and()` is removed. Use `.authorizeExchange(exchanges -> ...)`,
`.csrf(csrf -> csrf.disable())`, `.oauth2ResourceServer(oauth2 -> ...)`.

## 10. Use jwk-set-uri, not issuer-uri, for lazy JWKS fetch
`issuer-uri` calls OIDC discovery at startup and fails if Keycloak isn't up.
`jwk-set-uri` fetches on first token validation, so the gateway can start
before Keycloak. Trade-off: issuer validation is not automatic; add a
JwtValidators.createDefaultWithIssuer(...) when you need it.

## 11. 401 vs 403
Missing/invalid/expired token -> 401 with WWW-Authenticate: Bearer.
Valid token but insufficient authority -> 403. Week 2 only requires
authentication, so a valid token should always get 200.

## 12. Keycloak takes 20-40 seconds to start
First token request before Keycloak is ready will fail. Wait until the
token endpoint responds before hitting the gateway.

#### 13. `RequestRateLimiter` cannot use shortcut notation
Spring Cloud Gateway's `RequestRateLimiter` filter does not support compact shortcut syntax (e.g., `RequestRateLimiter=2, 2, #{@resolver}`). Configure it explicitly with `name: RequestRateLimiter` and `args:` (`redis-rate-limiter.replenishRate`, `redis-rate-limiter.burstCapacity`, `key-resolver`).
### Distributed Rate Limiter Proof (Week 3, Step 7)

| replicas | burstCapacity | 200 count | 429 count | expected max 200 | notes |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 1 | 20 | 20 | 0 | 20 | Baseline single-replica burst |
| 2 | 20 | 40 | 20 | 20 *(shared counter)* | 60-request two-replica burst (`8080` & `8081`); `X-RateLimit-Remaining` decremented `19` -> `18` across replicas; `replenishRate=10` accounts for `200`s above `20` during multi-second execution |

#### 14. `KeyResolver` must return a non-empty `Mono<String>`
If a custom `KeyResolver` emits an empty `Mono`, the rate limiter can fail or deny requests unexpectedly. Always derive a deterministic key (such as JWT subject/client or remote address) and fall back to a non-empty value like `"unknown"`.

#### 15. Two-replica testing is the real distributed proof — and account for token refill
Scaling with `docker compose up -d --scale gateway=2` fails if `docker-compose.yml` binds a static host port (`8080:8080`); run the second replica on a separate port (e.g., `8081:8080`) on the same Compose network pointing to Redis. In our 60-request burst across `8080` and `8081` (`burstCapacity=20`, `replenishRate=10`), we observed **40 `200`s and 20 `429`s** and verified `X-RateLimit-Remaining` dropping from `19` to `18` across ports — proving a shared Redis counter, while showing that refill during multi-second bursts pushes `200`s above the instantaneous `20`-token burst cap.
## 16. Resilience4j starter: reactive vs MVC
Gateway is WebFlux. Use `spring-cloud-starter-circuitbreaker-reactor-resilience4j`. The non-reactive `spring-cloud-starter-circuitbreaker-resilience4j` is for MVC and will not wire the Gateway filter — symptom is "No bean of type ReactiveCircuitBreakerFactory".

## 17. statusCodes is required for HTTP-level failures
CircuitBreaker only records exceptions by default. A 503 from the upstream is a "successful" exchange from the breaker's view unless you list it: `statusCodes: "500,503"` (or `500,502,503`). Without this, the circuit never opens on upstream 5xx.

## 18. TimeLimiter default 1000 ms overrides route timeouts
The CircuitBreaker filter injects a 1000 ms TimeLimiter into the bound Resilience4j instance. It sits outside the route's response-timeout and fires first. Fix: set `timeoutDuration` on the filter args AND configure `resilience4j.timelimiter.*`. Priority: TimeLimiter > route response-timeout > circuit-breaker slow-call stats.

## 19. fallbackUri only supports forward: scheme
`forward:/fallback/orders` is the supported form. External rerouting needs a second route with a matching Path predicate.

## 20. Fallback should return an error status
Return 503, not 200, from the fallback controller. A 200 fallback hides the outage from clients and from downstream retry logic.

## 21. Gateway metrics are OFF by default on 5.x
`spring.cloud.gateway.server.webflux.metrics.enabled` defaults to `false`.
Set it to `true` or `spring_cloud_gateway_requests_seconds_*` will not
appear in /actuator/prometheus — with no startup warning.

## 22. Gateway 5.0+ requires spring-boot-micrometer-tracing for metrics
GatewayMetricsAutoConfiguration is guarded by
@ConditionalOnClass(MicrometerTracingAutoConfiguration.class).
Without `org.springframework.boot:spring-boot-micrometer-tracing` on the
classpath, all gateway metrics silently disappear. You do not need to
configure tracing — the dependency only needs to be present.
This is a known issue: spring-cloud-gateway#4006.

## 23. GlobalFilter for outcome metrics must be LOWEST_PRECEDENCE
A filter that counts 429/503 outcomes must run outside the
RequestRateLimiter and CircuitBreaker filters, otherwise it observes the
pre-filter status and never sees a rejection. Use
Ordered.LOWEST_PRECEDENCE and record in doFinally, not then.

## 24. micrometer-registry-prometheus exposes /actuator/prometheus
Add the dependency and expose the endpoint via
management.endpoints.web.exposure.include. No extra configuration needed
for basic JVM + HTTP metrics.


## Week 2 — JWT Edge Authentication & Test Setup Gotchas

### 1. HTTP 500 Internal Server Error After Passing JWT Validation (Upstream Service Not Running)
- **Symptom:** Calling `http://localhost:8080/api/orders/abc-123` with a valid Bearer token returned `500 Internal Server Error` instead of `401` or `200`, while `Test-NetConnection -ComputerName localhost -Port 8081` reported `TcpTestSucceeded : False`.
- **Root Cause:** Spring Security validated the JWT successfully, so the request reached Spring Cloud Gateway's routing layer, which attempted to proxy to `http://localhost:8081` while `order-stub` was stopped (`docker compose ps` showed only `keycloak` running).
- **Fix:** Started the upstream stub container (`docker compose up -d order-stub`).

### 2. HTTP 500 Persisted Because `order-stub` Port `8081` Was Not Published to Windows Host
- **Symptom:** Even after starting `order-stub`, calling the gateway JAR running directly on Windows (`localhost:8080`) still returned `500 Internal Server Error`. `docker compose ps` showed `order-stub` listening on `8081/tcp` internally with no host port mapping (`0.0.0.0:8081->8081/tcp`), and `docker-compose.yml` configured `gateway` to use Docker DNS (`ORDER_STUB_URI: http://order-stub:8081`).
- **Root Cause:** A host-side `java -jar` process cannot resolve Docker internal hostnames (`order-stub`) or reach unmapped container ports (`8081/tcp`).
- **Fix:** Stopped the host-side `java -jar` process on port `8080`, packaged the gateway JAR (`.\mvnw -pl gateway -am -DskipTests package`), and ran `gateway` inside Docker Compose (`docker compose up -d --build gateway order-stub inventory-stub keycloak`) so all services communicated over the shared Compose network.

### 3. Compilation Error in `TestJwtSupport`: Unhandled `com.nimbusds.jose.JOSEException`
- **Symptom:** `mvnw testCompile` failed with `unreported exception com.nimbusds.jose.JOSEException; must be caught or declared to be thrown` (on `new RSASSASigner(RSA_KEY)`, `RSA_KEY.toRSAPublicKey()` inside `TestJwtSupport.publicKey()`, and `jwt.sign(SIGNER)`).
- **Root Cause:** Nimbus JOSE JWT declares checked `JOSEException` on key/signing operations, which caused a compile-time error when uncaught.
- **Fix:** Wrapped `new RSASSASigner(RSA_KEY)`, `RSA_KEY.toRSAPublicKey()`, and `jwt.sign(SIGNER)` in `try/catch (JOSEException ex)` blocks in `TestJwtSupport.java`, rethrowing `IllegalStateException`.

### 4. JUnit 5 `ParameterResolutionException` on `RoutingIT(WebTestClient client)`
- **Symptom:** Running `RoutingIT` failed with `No ParameterResolver registered for parameter [org.springframework.test.web.reactive.server.WebTestClient client] in constructor [dev.kev.gateway.RoutingIT(...)]`.
- **Root Cause:** JUnit 5 could not resolve `WebTestClient` through constructor parameter injection on `RoutingIT`.
- **Fix:** Replaced constructor injection with field injection (`@Autowired WebTestClient client;`).

### 5. `NoSuchBeanDefinitionException` for `WebTestClient` in Spring Boot 4
- **Symptom:** After switching to `@Autowired WebTestClient client`, Spring failed to load the `ApplicationContext` with `No qualifying bean of type 'org.springframework.test.web.reactive.server.WebTestClient' available`.
- **Root Cause:** Spring Boot 4 modularized test auto-configurations; `WebTestClient` auto-configuration requires the WebFlux test starter (`spring-boot-starter-webflux-test`) and `@AutoConfigureWebTestClient` on `@SpringBootTest` classes.
- **Fix:** Added `spring-boot-starter-webflux-test` (`<scope>test</scope>`) to `gateway/pom.xml` and annotated `RoutingIT` with `@AutoConfigureWebTestClient` (`org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient`).


**Week 3**
Distributed rate limiting with Redis
- **`unauthorized_client` on Keycloak token requests:** Using a `password` grant or a placeholder `client_secret` returns `Invalid client or Invalid client credentials`. Check `realm-export.json` for the exact `clientId` and `secret` (e.g., `gateway-client` / `gateway-secret` in `gateway-dev`), and use `grant_type=client_credentials` when confidential-client auth is configured.
- **Token refill skews multi-second burst tests:** A sequential PowerShell `curl.exe` loop (or `Start-Job` with spawn overhead) can let `RedisRateLimiter` refill tokens mid-run (`replenishRate=10`, `burstCapacity=20`), turning a shared-counter test into `30/30` `200`s or `50/10` / `40/20` splits. Always verify shared state directly with `X-RateLimit-Remaining` across ports (e.g., `19` on `8080` -> `18` on `8081`) and log wall-clock elapsed time alongside the counts.
- **Stale or expired tokens in parallel PowerShell bursts:** If parallel jobs return mostly `401`s (such as `57` `401`s and `3` `200`s), refresh `$TOKEN` immediately before the burst and ensure every worker receives the non-empty bearer token.
- **Empty `redis-cli KEYS "*request_rate_limiter*"` output:** No keys matching that wildcard does not always mean the limiter is disconnected. Buckets can expire, reset, use a different prefix/key format, or be empty between bursts—confirm with `X-RateLimit-Remaining` headers and `DBSIZE` first.
- **`redis-cli MONITOR` printing only `OK`:** `MONITOR` is a live command stream, not a point-in-time status check. Seeing `OK` with no lines means it is waiting; send requests from a second terminal to observe Redis traffic, then stop with `Ctrl+C`.

##week4
## PowerShell truncates nested actuator objects in default tables
`/actuator/circuitbreakers` can display `@{inventoryServiceCB=; orderServiceCB=}` when formatted with PowerShell's default table output. Pipe through `Select-Object -ExpandProperty circuitBreakers | Format-List *` or inspect raw JSON to see state and metrics.

## 22. HttpStatus uses value(), not code()
In Spring's `org.springframework.http.HttpStatus`, integer status codes are read with `.value()`. Calling `.code()` in Reactor Netty handlers fails to compile.

## 23. RANDOM_PORT tests need explicit WebTestClient binding
`@SpringBootTest(webEnvironment = RANDOM_PORT)` does not auto-register a `WebTestClient` bean for live Netty tests. Inject `@LocalServerPort` and bind via `WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build()`.

## 24. Stale Docker Compose images mask route and fallback fixes
If `gateway-1` is not rebuilt after YAML or `FallbackController` edits, requests can still hit old behavior (including unexpected `404`s). Rebuild with `docker compose up -d --build gateway` (and pull base images first after a crash).

## 25. HALF_OPEN probes can reopen the breaker on a single failure
With `permitted-number-of-calls-in-half-open-state: 2`, a failed or cold-start probe after restarting an upstream stub can trip the circuit back to `OPEN`. Wait past `wait-duration-in-open-state` once healthy and re-verify `state=CLOSED`.

## 25. Spring Boot exposes /health/liveness and /health/readiness automatically on Kubernetes
No `management.endpoint.health.probes.enabled` needed. Paths are `/actuator/health/liveness` and `/actuator/health/readiness`. Set `initialDelaySeconds` higher on liveness than readiness—and account for cold-start time (~30–40s) so pods don't log transient `Unhealthy` readiness warnings before Netty binds.

## 26. Traefik ingress on k3s uses ingressClassName: traefik
k3s ships Traefik as the default controller. Specifying `nginx` breaks Ingress with no error at apply time—just a missing address and 404s.

## 27. ArgoCD selfHeal reverts manual kubectl changes
`kubectl scale` / `kubectl edit` on an ArgoCD-managed resource will be overwritten on the next sync. That is the intended GitOps behaviour—if you need a temporary scale, change `values.yaml` and commit (or note pod counts in load-test runs).

## 28. Gatling 3.15 Maven plugin uses `-Dgatling.simulationClass`
In `gatling-maven-plugin` 4.21.7, pass `-Dgatling.simulationClass=gatling.OrderGatewaySimulation` (quoted in PowerShell as `"-Dgatling.simulationClass=gatling.OrderGatewaySimulation"`). Also ensure source files are UTF-8 without BOM so `javac` doesn't fail on `package`.

## week 5

## . Unauthenticated scrapes to `/actuator/prometheus` return `401 Unauthorized`
- **Symptom:** Piping `curl.exe -s http://localhost:8080/actuator/prometheus` into `Select-String` returned blank output; inspecting headers showed `HTTP/1.1 401 Unauthorized` with `WWW-Authenticate: Bearer`.
- **Cause:** Actuator endpoints are protected by the gateway's OAuth2 resource server configuration, so unauthenticated requests never reach the Prometheus exporter.
- **Fix:** Pass `-H "Authorization: Bearer $TOKEN"` when scraping `/actuator/prometheus` (or explicitly permit/protect the scrape path per your security policy).

### . Missing `gateway_outcome_total` despite `spring_cloud_gateway_requests_seconds_count`
- **Symptom:** Built-in `spring_cloud_gateway_requests_seconds_count` lines (`200`, `503`) appeared, but `gateway_outcome_total` and `429` lines were absent.
- **Cause:** No `429` burst had been triggered yet, and the running `gateway` container image was stale before rebuilding `OutcomeMetricsFilter`.
- **Fix:** Confirm `OutcomeMetricsFilter` is compiled into the image via `docker compose up -d --build gateway`, then generate `503` fallback (and parallel `429` burst) traffic before scraping.

### . Connection refused (`000`) immediately after `docker compose up -d --build gateway`
- **Symptom:** `curl` reported `000 000 000` right after rebuilding `gateway`.
- **Cause:** Spring Boot was still booting (roughly 40 seconds to `Started GatewayApplication` in the container).
- **Fix:** Verify container health with `docker compose ps gateway` and `docker compose logs --tail=60 gateway`, then retry once Netty is listening on port `8080`.

### . Stale/expired `$TOKEN` causes `401` mid-verification
- **Symptom:** Previously working calls to `/api/orders/abc-123` returned `401 401 401` after rebuild/outage steps.
- **Cause:** The Keycloak client-credentials access token expired or was not present in the current shell context.
- **Fix:** Refresh `$TOKEN` from `/realms/gateway-dev/protocol/openid-connect/token` and check `$TOKEN.Length` before running traffic and scrape checks.

### . `OutcomeMetricsFilter` records `routeId="unknown"` on fallback/error responses
- **Symptom:** `gateway_outcome_total{application="gateway",outcome="fallback",routeId="unknown"} 1.0`.
- **Cause:** Reading only `ServerWebExchangeUtils.GATEWAY_PREDICATE_ROUTE_ATTR` inside `doFinally` can return `null` or lose the route after `forward:/fallback/...` dispatch.
- **Fix:** Resolve `Route` from `GATEWAY_ROUTE_ATTR` first (falling back to `GATEWAY_PREDICATE_ROUTE_ATTR`), cache the resolved `routeId` on the exchange before `chain.filter(exchange)`, and rebuild `gateway`. Verified as `routeId="order-route"`.
## week 6 last week load testing and the like
### 25. PowerShell `Set-Content -Encoding utf8` breaks `javac` with `\ufeff` (UTF-8 BOM)
* **Symptom:** `maven-compiler-plugin` fails on `OrderGatewaySimulation.java:[1,1] illegal character: '\ufeff'`.
* **Cause:** Windows PowerShell 5.1 writes a UTF-8 Byte Order Mark by default when using `Set-Content -Encoding utf8`.
* **Fix:** Write Java/XML files without a BOM using `[System.IO.File]::WriteAllText($path, $content, (New-Object System.Text.UTF8Encoding($false)))`. Verify the first three bytes are not `EF BB BF`.

### 26. `gatling-maven-plugin` 4.21.7 requires `-Dgatling.simulationClass` (and quoting in PowerShell)
* **Symptom:** `Unknown lifecycle phase ".simulationClass=gatling.OrderGatewaySimulation"`.
* **Cause:** Using `-DsimulationClass` instead of `-Dgatling.simulationClass`, or PowerShell splitting the unquoted `-D` property.
* **Fix:** Pass `"-Dgatling.simulationClass=gatling.OrderGatewaySimulation"` quoted in PowerShell, or configure `<simulationClass>` inside `gatling/pom.xml` and run `.\mvnw.cmd -f gatling\pom.xml gatling:test`.

### 27. Readiness probe fires before Spring Boot finishes binding port 8080
* **Symptom:** `Warning Unhealthy ... Readiness probe failed: connect: connection refused` during startup, even though pods become `1/1 Running` shortly after.
* **Cause:** `GatewayApplication` took ~37s to start on local Kubernetes, while `readinessProbe.initialDelaySeconds` is `20s`.
* **Fix:** Increase `readinessProbe.initialDelaySeconds` to `40` (or add a `startupProbe`) in `helm/gateway/templates/deployment.yaml`.

### 28. ArgoCD `selfHeal: true` reverts manual `kubectl scale` during load tests
* **Symptom:** Running `kubectl -n gateway scale deployment gateway-gateway --replicas=1` or `4` drifts back to the Helm/Git desired count or HPA `minReplicas` (`2`).
* **Cause:** ArgoCD continuously reconciles the Deployment against Git when `selfHeal: true` is enabled.
* **Fix:** Either pause auto-sync temporarily during load-test sweeps, or drive replica changes through Git commits / `values.yaml`. Always log `kubectl -n gateway get pods` alongside each Gatling report.