package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

/** Verifies repeated imports with existing branches keep {@code /health/live} UP (#11762). */
@QuarkusTest
@TestProfile(ImportDuplicateBranchLivenessTest.LivenessThresholdProfile.class)
public class ImportDuplicateBranchLivenessTest extends AbstractResourceTestBase {

    public static class LivenessThresholdProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("apicurio.metrics.persistence-exception-liveness-check.error-threshold", "1",
                    "apicurio.metrics.persistence-exception-liveness-check.counter-reset-window-duration.seconds",
                    "3600");
        }
    }

    @Test
    public void reimportingExistingDataKeepsPersistenceLivenessHealthy() throws Exception {
        String groupId = TestUtils.generateGroupId();
        createArtifact(groupId, TestUtils.generateArtifactId(), ArtifactType.JSON, "{}",
                ContentTypes.APPLICATION_JSON);
        byte[] exportZip = given().when().accept("application/zip").queryParam("groupId", groupId)
                .get("/registry/v3/admin/export").then().statusCode(200).extract().asByteArray();
        for (int i = 0; i < 2; i++) {
            given().when().contentType("application/zip").header("X-Registry-Preserve-ContentId", "true")
                    .header("X-Registry-Preserve-GlobalId", "true").queryParam("requireEmptyRegistry", "false")
                    .body(exportZip).post("/registry/v3/admin/import").then().statusCode(204);
        }
        given().when().get("http://localhost:" + managementTestPort + "/health/live").then().statusCode(200)
                .body("status", equalTo("UP"))
                .body("checks.find { it.name == 'PersistenceExceptionLivenessCheck' }.status", equalTo("UP"))
                .body("checks.find { it.name == 'PersistenceExceptionLivenessCheck' }.data.errorCount", equalTo(0));
    }
}
