package io.apicurio.registry.noprofile;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;

@QuarkusTest
public class CanonicalSearchArtifactTypeTest {

    private static final String[] PATHS = {
            "/apis/registry/v3/search/artifacts",
            "/apis/registry/v3/search/versions",
            "/apis/registry/v2/search/artifacts"
    };

    private static final String SCHEMA =
            "{\"type\":\"record\",\"name\":\"R\",\"fields\":[{\"name\":\"x\",\"type\":\"int\"}]}";

    @Test
    public void rejectsInvalidArtifactType() {
        for (String path : PATHS) {
            for (String type : new String[] { "INVALID_TYPE", "avro", "" }) {
                search(path, type, 400);
            }
        }
    }

    @Test
    public void acceptsValidArtifactType() {
        for (String path : PATHS) {
            search(path, "AVRO", 200);
        }
    }

    private void search(String path, String type, int expectedStatus) {
        given()
                .contentType("application/json")
                .queryParam("canonical", true)
                .queryParam("artifactType", type)
                .body(SCHEMA)
                .when()
                .post(path)
                .then()
                .statusCode(expectedStatus);
    }
}
