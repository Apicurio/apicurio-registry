package io.apicurio.registry.ccompat.rest;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;

@QuarkusTest
@TestProfile(GroupConcatProfile.class)
@Tag(ApicurioTestTags.SLOW)
public class CCompatSchemasGroupConcatTest extends AbstractResourceTestBase {

    private static final String SCHEMA = "{\"schema\": \"{\\\"type\\\": \\\"string\\\"}\"}";

    @Test
    public void testGetSchemasUsesGroupConcatSubjects() {
        String groupId = TestUtils.generateGroupId();
        String artifactId = TestUtils.generateArtifactId();
        String subject = groupId + ":" + artifactId;

        int id = given().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST).body(SCHEMA)
                .post("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200)
                .extract().path("id");

        // The listing must name subjects the same way GET /subjects does
        given().when().get("/ccompat/v7/subjects").then().statusCode(200).body("$", hasItem(subject));

        // subjectPrefix matches the group-concat subject
        given().when().get("/ccompat/v7/schemas?subjectPrefix={prefix}", groupId + ":").then()
                .statusCode(200).body("$", hasSize(1)).body("[0].subject", equalTo(subject))
                .body("[0].version", equalTo(1)).body("[0].id", equalTo(id));

        // and no longer the bare artifact ID
        given().when().get("/ccompat/v7/schemas?subjectPrefix={prefix}", artifactId).then()
                .statusCode(200).body("$", empty());
    }
}
