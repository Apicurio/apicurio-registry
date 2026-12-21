package io.apicurio.registry.noprofile.ccompat.rest;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.ccompat.rest.ContentTypes;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

@QuarkusTest
public class CCompatSchemasListingTest extends AbstractResourceTestBase {

    private static final String SCHEMA = "{\"schema\": \"{\\\"type\\\": \\\"string\\\"}\"}";
    private static final String JSON_SCHEMA = "{\"schemaType\": \"JSON\", \"schema\": \"{\\\"type\\\": \\\"object\\\", "
            + "\\\"properties\\\": {\\\"name\\\": {\\\"type\\\": \\\"string\\\"}}}\"}";
    private static final String PROTOBUF_SCHEMA = "{\"schemaType\": \"PROTOBUF\", "
            + "\"schema\": \"syntax = \\\"proto3\\\"; message M { string a = 1; }\"}";
    private static final String OPENAPI_CONTENT = "{\"openapi\": \"3.0.2\", \"info\": {\"title\": \"t\", "
            + "\"version\": \"1\"}, \"paths\": {}}";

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

    @ParameterizedTest
    @ValueSource(strings = { "v7", "v8" })
    public void testGetSchemasSkipsNonCcompatTypes(String apiVersion) throws Exception {
        String prefix = TestUtils.generateSubject();
        String avroSubject = prefix + "-avro";
        String jsonSubject = prefix + "-json";
        String protobufSubject = prefix + "-protobuf";
        createArtifact(prefix + "-openapi", ArtifactType.OPENAPI, OPENAPI_CONTENT, "application/json");
        register(apiVersion, avroSubject, SCHEMA);
        register(apiVersion, jsonSubject, JSON_SCHEMA);
        register(apiVersion, protobufSubject, PROTOBUF_SCHEMA);

        // GET /subjects leaves out types the ccompat API does not manage, so the listing must too,
        // and it must keep all three types it does manage.
        given().when().get("/ccompat/{v}/schemas?subjectPrefix={prefix}", apiVersion, prefix).then()
                .statusCode(200).body("subject", containsInAnyOrder(avroSubject, jsonSubject, protobufSubject));
    }

    @ParameterizedTest
    @ValueSource(strings = { "v7", "v8" })
    public void testGetSchemasReturnsContentIds(String apiVersion) {
        String prefix = TestUtils.generateSubject();
        int idA = register(apiVersion, prefix + "-a", SCHEMA);
        int idB = register(apiVersion, prefix + "-b", SCHEMA);

        // Same content under two subjects: outside legacy mode the id is the content ID, so both match
        given().when().get("/ccompat/{v}/schemas?subjectPrefix={prefix}", apiVersion, prefix).then()
                .statusCode(200).body("$", hasSize(2))
                .body("[0].subject", equalTo(prefix + "-a")).body("[0].id", equalTo(idA))
                .body("[1].subject", equalTo(prefix + "-b")).body("[1].id", equalTo(idA))
                .body("[1].id", equalTo(idB));
    }

    private int register(String apiVersion, String subject, String body) {
        return given().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST).body(body)
                .post("/ccompat/{v}/subjects/{subject}/versions", apiVersion, subject).then().statusCode(200)
                .extract().path("id");
    }
}
