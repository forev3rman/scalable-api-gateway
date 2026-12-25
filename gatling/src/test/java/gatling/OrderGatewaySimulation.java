package gatling;

import io.gatling.javaapi.core.*;
import io.gatling.javaapi.http.*;
import static io.gatling.javaapi.core.CoreDsl.*;
import static io.gatling.javaapi.http.HttpDsl.*;

public class OrderGatewaySimulation extends Simulation {
    private static final String TOKEN = System.getenv("GATEWAY_TOKEN");
    private static final String BASE_URL = System.getenv()
            .getOrDefault("GATEWAY_URL", "http://localhost:8088");

    HttpProtocolBuilder httpProtocol = http
            .baseUrl(BASE_URL)
            .acceptHeader("application/json")
            .authorizationHeader(TOKEN != null && !TOKEN.isBlank() ? "Bearer " + TOKEN : "");

    ScenarioBuilder scn = scenario("Order route load")
            .exec(
                    http("get-order")
                            .get("/api/orders/abc-123")
                            .check(status().in(200, 401, 429, 503))
            );

    {
        setUp(
                scn.injectOpen(
                        rampUsers(50).during(10),
                        constantUsersPerSec(20).during(30)
                )
        ).protocols(httpProtocol);
    }
}
