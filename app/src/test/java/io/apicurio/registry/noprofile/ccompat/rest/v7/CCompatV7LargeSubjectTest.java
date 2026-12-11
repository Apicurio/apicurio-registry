package io.apicurio.registry.noprofile.ccompat.rest.v7;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.ccompat.rest.ContentTypes;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;

/**
 * Verifies that subjects with more than 500 versions are not truncated on listing or deletion,
 * and that soft-deleting a subject only reports and disables versions that were still active.
 */
@QuarkusTest
public class CCompatV7LargeSubjectTest extends AbstractResourceTestBase {

    private static final int OVER_OLD_CAP_VERSIONS = 501;

    static void registerVersion(String subject, int index) {
        String body = "{\"schema\":\"{\\\"type\\\":\\\"record\\\",\\\"name\\\":\\\"R\\\","
                + "\\\"fields\\\":[{\\\"name\\\":\\\"f" + index
                + "\\\",\\\"type\\\":\\\"string\\\"}]}\",\"schemaType\":\"AVRO\"}";

        given().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST)
                .body(body)
                .post("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200);
    }

    static void verifyListAndDelete(String subject, int versionCount) {
        given().when().get("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200)
                .body("$", hasSize(versionCount))
                .body("$", hasItems(1, versionCount));

        given().when().queryParam("offset", versionCount - 1).queryParam("limit", 2)
                .get("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200)
                .body("$", contains(versionCount));

        given().when().get("/ccompat/v8/subjects/{subject}/versions", subject).then().statusCode(200)
                .body("$", hasSize(versionCount))
                .body("$", hasItems(1, versionCount));

        given().when().delete("/ccompat/v7/subjects/{subject}", subject).then().statusCode(200)
                .body("$", hasSize(versionCount))
                .body("$", hasItems(1, versionCount));

        given().when().get("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(404);

        given().when().queryParam("deleted", true)
                .get("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200)
                .body("$", hasSize(versionCount))
                .body("$", hasItems(1, versionCount));

        given().when().queryParam("permanent", true)
                .delete("/ccompat/v7/subjects/{subject}", subject).then().statusCode(200)
                .body("$", hasSize(versionCount))
                .body("$", hasItems(1, versionCount));

        given().when().queryParam("deleted", true)
                .get("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(404);
    }

    @Test
    public void testListAndDeleteSubjectWithOver500Versions() {
        String subject = TestUtils.generateSubject();

        for (int i = 1; i <= OVER_OLD_CAP_VERSIONS; i++) {
            registerVersion(subject, i);
        }

        verifyListAndDelete(subject, OVER_OLD_CAP_VERSIONS);
    }

    @Test
    public void testSoftDeleteSkipsAlreadyDisabledVersions() {
        String subject = TestUtils.generateSubject();

        for (int i = 1; i <= 5; i++) {
            registerVersion(subject, i);
        }

        given().when().delete("/ccompat/v7/subjects/{subject}/versions/2", subject).then().statusCode(200)
                .body(equalTo("2"));

        given().when().delete("/ccompat/v7/subjects/{subject}", subject).then().statusCode(200)
                .body("$", contains(1, 3, 4, 5));

        given().when().get("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(404);

        given().when().queryParam("deleted", true)
                .get("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200)
                .body("$", contains(1, 2, 3, 4, 5));

        given().when().queryParam("permanent", true)
                .delete("/ccompat/v7/subjects/{subject}", subject).then().statusCode(200)
                .body("$", contains(1, 2, 3, 4, 5));
    }
}
