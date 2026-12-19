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
import jakarta.inject.Inject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

/**
 * Verifies that re-importing existing data (which hits existing branches such as "latest")
 * does not increment {@code PersistenceExceptionLivenessCheck} or flip {@code /health/live}
 * to 503 DOWN (#11762).
 */
public abstract class AbstractImportDuplicateBranchLivenessTest extends AbstractResourceTestBase {

    @Inject
    @Current
    RegistryStorage storage;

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
            byte[] importZip = sanitizeZipEntryNames(exportZip);

            for (int i = 0; i < 7; i++) {
                given().when()
                        .contentType("application/zip")
                        .header("X-Registry-Preserve-ContentId", "true")
                        .header("X-Registry-Preserve-GlobalId", "true")
                        .queryParam("requireEmptyRegistry", "false")
                        .body(importZip)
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
                    .body("checks.find { it.name == 'PersistenceExceptionLivenessCheck' }.data.errorCount", equalTo(0));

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

    /**
     * Strips colons from zip entry names (specifically the ISO timestamp in the exported manifest
     * filename) so Windows runners can unpack the zip without hitting #11578.
     */
    private static byte[] sanitizeZipEntryNames(byte[] sourceZip) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(sourceZip));
                ZipOutputStream zos = new ZipOutputStream(out)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                ZipEntry copy = new ZipEntry(entry.getName().replace(':', '-'));
                zos.putNextEntry(copy);
                if (!entry.isDirectory()) {
                    zis.transferTo(zos);
                }
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
