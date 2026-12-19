package io.apicurio.registry.ccompat.rest;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;

@QuarkusTest
@TestProfile(LegacyIdModeProfile.class)
@Tag(ApicurioTestTags.SLOW)
public class CCompatSchemasLegacyIdModeTest extends AbstractResourceTestBase {

    private static final String SCHEMA = "{\"schema\": \"{\\\"type\\\": \\\"string\\\"}\"}";

    @Test
    public void testGetSchemasReturnsGlobalIds() {
        String prefix = TestUtils.generateSubject();
        int idA = register(prefix + "-a");
        int idB = register(prefix + "-b");

        // Same content under two subjects: in legacy mode each version has its own global ID
        given().when().get("/ccompat/v7/schemas?subjectPrefix={prefix}", prefix).then().statusCode(200)
                .body("$", hasSize(2))
                .body("[0].subject", equalTo(prefix + "-a")).body("[0].id", equalTo(idA))
                .body("[1].subject", equalTo(prefix + "-b")).body("[1].id", equalTo(idB))
                .body("[1].id", not(equalTo(idA)));
    }

    private int register(String subject) {
        return given().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST).body(SCHEMA)
                .post("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200)
                .extract().path("id");
    }
}
