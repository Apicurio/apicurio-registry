package io.apicurio.registry.noprofile.ccompat.rest.v7;

import io.apicurio.registry.AbstractResourceTestBase;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

/**
 * An unknown schemaType in a ccompat subjects request is a client error and must return 422,
 * not 500. See https://github.com/Apicurio/apicurio-registry/issues/11819
 */
@QuarkusTest
public class CCompatUnknownSchemaTypeTest extends AbstractResourceTestBase {

    private static final String RECORD_SCHEMA = "\"schema\":\"{\\\"type\\\":\\\"record\\\",\\\"name\\\":\\\"R\\\","
            + "\\\"fields\\\":[{\\\"name\\\":\\\"x\\\",\\\"type\\\":\\\"int\\\"}]}\"";

    private static String body(String schemaType) {
        return "{" + RECORD_SCHEMA + ",\"schemaType\":\"" + schemaType + "\"}";
    }

    private void assertUnknownTypeRejected(String path, String subject, String schemaType) {
        given().contentType(CT_JSON).body(body(schemaType)).post(path, subject).then()
                .statusCode(422)
                .body("error_code", equalTo(42201));
    }

    @Test
    public void testUnknownSchemaTypeReturns422() {
        String subject = "unknown-type-" + UUID.randomUUID();
        given().contentType(CT_JSON).body("{" + RECORD_SCHEMA + "}")
                .post("/ccompat/v7/subjects/{s}/versions", subject).then().statusCode(200);

        for (String version : new String[] {"v7", "v8"}) {
            String base = "/ccompat/" + version + "/subjects/{s}";
            // New subject
            assertUnknownTypeRejected(base + "/versions", "missing-" + UUID.randomUUID(), "NOPE");
            // Existing subject
            assertUnknownTypeRejected(base + "/versions", subject, "NOPE");
            assertUnknownTypeRejected(base + "/versions", subject, "avro");
            assertUnknownTypeRejected(base + "/versions", subject, "");
            // Lookup by content
            assertUnknownTypeRejected(base, subject, "NOPE");
            // Lookup by version
            assertUnknownTypeRejected(base + "/versions/1", subject, "NOPE");
        }
    }

    @Test
    public void testKnownSchemaTypeStillWorks() {
        String subject = "known-type-" + UUID.randomUUID();
        given().contentType(CT_JSON).body(body("AVRO"))
                .post("/ccompat/v7/subjects/{s}/versions", subject).then().statusCode(200);
        given().contentType(CT_JSON).body(body("AVRO"))
                .post("/ccompat/v7/subjects/{s}", subject).then().statusCode(200);
        String mismatch = "{\"schema\":\"{\\\"type\\\":\\\"string\\\"}\",\"schemaType\":\"PROTOBUF\"}";
        given().contentType(CT_JSON).body(mismatch)
                .post("/ccompat/v7/subjects/{s}/versions", subject).then().statusCode(422)
                .body("error_code", equalTo(42201));
    }
}
