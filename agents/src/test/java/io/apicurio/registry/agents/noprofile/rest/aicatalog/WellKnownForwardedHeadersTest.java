package io.apicurio.registry.agents.noprofile.rest.aicatalog;

import io.apicurio.registry.AbstractResourceTestBase;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.RestAssured;
import io.restassured.response.ValidatableResponse;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.startsWith;

/**
 * With Quarkus' proxy address forwarding enabled, the AI Catalog uses the external scheme, host and port that
 * the proxy forwards. {@link WellKnownAiCatalogTest} covers the default, where the headers are ignored.
 */
@QuarkusTest
@TestProfile(WellKnownForwardedHeadersTest.Profile.class)
public class WellKnownForwardedHeadersTest extends AbstractResourceTestBase {

    public static class Profile extends AiCatalogEnabledProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            Map<String, String> props = new HashMap<>(super.getConfigOverrides());
            props.put("quarkus.http.proxy.proxy-address-forwarding", "true");
            props.put("quarkus.http.proxy.enable-forwarded-host", "true");
            return props;
        }
    }

    @Test
    public void testForwardedHostAndProtoAreUsed() {
        getCatalog("registry.example.com", "https")
                .body("host.identifier", equalTo("registry.example.com:443"))
                .body("entries.find { it.type == 'application/ai-registry+json' }.identifier",
                        startsWith("urn:air:registry.example.com:443:"))
                .body("entries.find { it.type == 'application/ai-registry+json' }.url",
                        equalTo("https://registry.example.com/.well-known/ard/search"));
    }

    @Test
    public void testForwardedHostWithPortIsUsed() {
        getCatalog("registry.example.com:8443", "https")
                .body("host.identifier", equalTo("registry.example.com:8443"))
                .body("entries.find { it.type == 'application/ai-registry+json' }.url",
                        equalTo("https://registry.example.com:8443/.well-known/ard/search"));
    }

    private static ValidatableResponse getCatalog(String forwardedHost, String forwardedProto) {
        int port = ConfigProvider.getConfig().getValue("quarkus.http.test-port", Integer.class);
        return RestAssured.given()
                .baseUri("http://localhost:" + port)
                .header("X-Forwarded-Host", forwardedHost)
                .header("X-Forwarded-Proto", forwardedProto)
                .when()
                .get("/.well-known/ai-catalog.json")
                .then()
                .statusCode(200);
    }
}
