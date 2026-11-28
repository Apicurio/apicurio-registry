package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.rest.client.models.RoleMapping;
import io.apicurio.registry.rest.client.models.RoleType;
import io.apicurio.registry.utils.tests.ApplicationRbacEnabledProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.path.json.JsonPath;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests pagination normalization for /registry/v3/admin/roleMappings.
 * Negative and overflowing offset/limit parameters must be safely normalized instead
 * of causing an SQL syntax exception or HTTP 500 error.
 */
@QuarkusTest
@TestProfile(ApplicationRbacEnabledProfile.class)
public class RoleMappingsPaginationTest extends AbstractResourceTestBase {

    private static final long OVER_INT_MAX = 2147483648L;

    @Test
    public void testRoleMappingsPagination() throws Exception {
        String path = "/registry/v3/admin/roleMappings";

        // Create 2 role mappings
        for (int idx = 0; idx < 2; idx++) {
            RoleMapping mapping = new RoleMapping();
            mapping.setPrincipalId("user-" + UUID.randomUUID());
            mapping.setRole(RoleType.DEVELOPER);
            mapping.setPrincipalName("Test User " + idx);
            given().contentType(CT_JSON).body(mapping).post(path).then().statusCode(204);
        }

        // A negative limit is normalized to 1.
        given().queryParam("limit", -1).get(path).then().statusCode(200)
                .body("roleMappings.size()", equalTo(1));

        // A negative offset is normalized to 0.
        given().queryParam("offset", -1).queryParam("limit", 1).get(path).then().statusCode(200)
                .body("roleMappings.size()", equalTo(1));

        // limit=0 keeps its empty-page semantics.
        given().queryParam("limit", 0).get(path).then().statusCode(200)
                .body("roleMappings.size()", equalTo(0));

        // An offset exceeding Integer.MAX_VALUE is clamped, returning an empty page.
        given().queryParam("offset", OVER_INT_MAX).get(path).then().statusCode(200)
                .body("roleMappings.size()", equalTo(0));

        // An overflowing limit is clamped without wrapping, returning all entries in one page.
        JsonPath page = given().queryParam("limit", OVER_INT_MAX).get(path).then().statusCode(200)
                .extract().jsonPath();
        int returned = page.getList("roleMappings").size();
        assertEquals(page.getInt("count"), returned);
        assertThat(returned, greaterThanOrEqualTo(2));
    }
}
