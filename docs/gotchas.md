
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
