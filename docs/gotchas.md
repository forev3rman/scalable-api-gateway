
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