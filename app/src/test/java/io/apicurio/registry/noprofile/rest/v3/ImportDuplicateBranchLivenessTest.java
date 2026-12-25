package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.rest.client.models.CreateArtifact;
import io.apicurio.registry.rest.client.models.CreateBranch;
import io.apicurio.registry.rest.client.models.CreateVersion;
import io.apicurio.registry.rest.client.models.VersionContent;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

/**
 * Verifies that re-importing existing data (which hits existing branches such as "latest")
 * does not increment {@code PersistenceExceptionLivenessCheck} or flip {@code /health/live}
 * to 503 DOWN (#11762).
 */
@QuarkusTest
@TestProfile(ImportDuplicateBranchLivenessTest.LivenessThresholdProfile.class)
public class ImportDuplicateBranchLivenessTest extends AbstractResourceTestBase {

    @Inject
    @Current
    RegistryStorage storage;

    /**
     * Lowers the liveness threshold to 1 so even two unignored persistence exceptions would drive
     * {@code /health/live} to DOWN immediately.
     */
    public static class LivenessThresholdProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "apicurio.metrics.persistence-exception-liveness-check.error-threshold", "1",
                    "apicurio.metrics.persistence-exception-liveness-check.counter-reset-window-duration.seconds",
                    "3600");
        }
    }

    @Test
    public void reimportingExistingDataKeepsPersistenceLivenessHealthy() throws Exception {
        String groupId = TestUtils.generateGroupId();
        String artifactId = "reimport-liveness-" + TestUtils.generateArtifactId();
        boolean artifactCreated = false;
        try {
            CreateArtifact createArtifact = new CreateArtifact();
            createArtifact.setArtifactId(artifactId);
            createArtifact.setArtifactType(ArtifactType.AVRO);
            CreateVersion firstVersion = new CreateVersion();
            firstVersion.setVersion("1");
            VersionContent versionContent = new VersionContent();
            versionContent.setContent("{\"type\":\"record\",\"name\":\"T\",\"namespace\":\"x\","
                    + "\"fields\":[{\"name\":\"a\",\"type\":\"string\"}]}");
            versionContent.setContentType(ContentTypes.APPLICATION_JSON);
            firstVersion.setContent(versionContent);
            createArtifact.setFirstVersion(firstVersion);

            clientV3.groups().byGroupId(groupId).artifacts().post(createArtifact);
            artifactCreated = true;

            CreateBranch customBranch = new CreateBranch();
            customBranch.setBranchId("custom");
            customBranch.setVersions(List.of("1"));
            clientV3.groups().byGroupId(groupId).artifacts().byArtifactId(artifactId)
                    .branches().post(customBranch);

            byte[] exportZip = given().when()
                    .accept("application/zip")
                    .queryParam("groupId", groupId)
                    .get("/registry/v3/admin/export")
                    .then()
                    .statusCode(200)
                    .extract()
                    .asByteArray();

            for (int i = 0; i < 2; i++) {
                given().when()
                        .contentType("application/zip")
                        .header("X-Registry-Preserve-ContentId", "true")
                        .header("X-Registry-Preserve-GlobalId", "true")
                        .queryParam("requireEmptyRegistry", "false")
                        .body(exportZip)
                        .post("/registry/v3/admin/import")
                        .then()
                        .statusCode(204);
            }

            given().when()
                    .get("http://localhost:" + managementTestPort + "/health/live")
                    .then()
                    .statusCode(200)
                    .body("status", equalTo("UP"))
                    .body("checks.find { it.name == 'PersistenceExceptionLivenessCheck' }.status", equalTo("UP"))
                    .body("checks.find { it.name == 'PersistenceExceptionLivenessCheck' }.data.errorCount",
                            equalTo(0));

            GA ga = new GA(groupId, artifactId);
            var latestVersions = storage.getBranchVersions(ga, BranchId.LATEST, 0, 10);
            Assertions.assertEquals(1, latestVersions.getCount());
            Assertions.assertEquals("1", latestVersions.getVersions().get(0).getVersion());
            var customVersions = storage.getBranchVersions(ga, new BranchId("custom"), 0, 10);
            Assertions.assertEquals(1, customVersions.getCount());
            Assertions.assertEquals("1", customVersions.getVersions().get(0).getVersion());
        } finally {
            if (artifactCreated) {
                storage.deleteArtifact(groupId, artifactId);
            }
            if (storage.isGroupExists(groupId)) {
                storage.deleteGroup(groupId);
            }
        }
    }
}
