package io.apicurio.registry.noprofile.ccompat.rest;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.ccompat.rest.ContentTypes;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

@QuarkusTest
public class CCompatSchemasListingTest extends AbstractResourceTestBase {

    private static final String SCHEMA = "{\"schema\": \"{\\\"type\\\": \\\"string\\\"}\"}";

    @ParameterizedTest
    @ValueSource(strings = { "v7", "v8" })
    public void testGetSchemasReturnsIdentifyingFields(String apiVersion) {
        String subject = TestUtils.generateSubject();

        int id = given().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST).body(SCHEMA)
                .post("/ccompat/{v}/subjects/{subject}/versions", apiVersion, subject).then().statusCode(200)
                .extract().path("id");

        // The listing returns the same Schema bean as the single-schema endpoints, so
        // subject, version and id must be populated and not just the schema content.
        given().when().get("/ccompat/{v}/schemas?subjectPrefix={prefix}", apiVersion, subject).then()
                .statusCode(200).body("$", hasSize(1)).body("[0].subject", equalTo(subject))
                .body("[0].version", equalTo(1)).body("[0].id", equalTo(id))
                .body("[0].schema", notNullValue());
    }
}
