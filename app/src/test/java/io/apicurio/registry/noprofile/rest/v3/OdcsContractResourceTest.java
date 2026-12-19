package io.apicurio.registry.noprofile.rest.v3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
public class OdcsContractResourceTest extends AbstractResourceTestBase {

    private static final String GROUP = "OdcsContractResourceTest";

    private static final String AVRO_SCHEMA = """
            {
              "type": "record",
              "name": "OrderEvent",
              "fields": [
                {"name": "orderId", "type": "string"},
                {"name": "customerEmail", "type": "string", "tags": ["PII", "EMAIL"]},
                {"name": "totalAmount", "type": "double"}
              ]
            }
            """;

    private String odcsContract(String schemaGroupId, String schemaArtifactId) {
        return "apiVersion: v3.1.0\n"
                + "kind: DataContract\n"
                + "id: test-contract-" + UUID.randomUUID() + "\n"
                + "info:\n"
                + "  title: Test Contract\n"
                + "  version: 1.0.0\n"
                + "  status: active\n"
                + "  dataClassification: confidential\n"
                + "team:\n"
                + "  name: test-team\n"
                + "  domain: testing\n"
                + "  contact: test@example.com\n"
                + "schemas:\n"
                + "  - name: OrderEvent\n"
                + "    type: avro\n"
                + "    location: " + schemaGroupId + "/" + schemaArtifactId + ":latest\n"
                + "    fields:\n"
                + "      customerEmail:\n"
                + "        pii: true\n"
                + "        tags:\n"
                + "          - PII\n"
                + "          - EMAIL\n"
                + "quality:\n"
                + "  accuracy:\n"
                + "    - name: positive-amount\n"
                + "      expression: totalAmount > 0\n"
                + "      threshold: 1.0\n"
                + "  freshness:\n"
                + "    maxStaleness: PT5M\n"
                + "serviceLevel:\n"
                + "  availability: 0.999\n";
    }

    @Test
    public void testSubmitAndGetContract() throws Exception {
        String artifactId = "testSubmitAndGet-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, AVRO_SCHEMA,
                ContentTypes.APPLICATION_JSON);

        String contract = odcsContract(GROUP, artifactId);

        given()
                .when()
                .header("Content-Type", "application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contract.getBytes())
                .post("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(200)
                .body("contractId", notNullValue())
                .body("projection.rulesApplied", equalTo(1))
                .body("projection.labelsApplied", greaterThanOrEqualTo(1));
    }

    @Test
    public void testUpdateMetadataOnProjectedContractReturnsMetadata() throws Exception {
        String artifactId = "testUpdateMetadataProjected-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, AVRO_SCHEMA,
                ContentTypes.APPLICATION_JSON);

        given()
                .when()
                .header("Content-Type", "application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(odcsContract(GROUP, artifactId).getBytes())
                .post("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(200);

        given()
                .when()
                .contentType(ContentTypes.APPLICATION_JSON)
                .pathParam("groupId", GROUP)
                .pathParam("artifactId", artifactId)
                .body("{\"ownerTeam\": \"probe-team\", \"status\": \"DEPRECATED\"}")
                .put("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/metadata")
                .then()
                .statusCode(200)
                .body("ownerTeam", equalTo("probe-team"))
                .body("status", equalTo("DEPRECATED"));
    }

    @Test
    public void testListContracts() throws Exception {
        String artifactId = "testListContracts-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, AVRO_SCHEMA,
                ContentTypes.APPLICATION_JSON);

        String contract = odcsContract(GROUP, artifactId);

        given()
                .when()
                .header("Content-Type", "application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contract.getBytes())
                .post("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(200);

        given()
                .when()
                .pathParam("groupId", GROUP)
                .get("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(200)
                .body("$", hasSize(greaterThanOrEqualTo(1)));
    }

    @Test
    public void testSubmitInvalidYaml() {
        given()
                .when()
                .header("Content-Type", "application/x-yaml")
                .pathParam("groupId", GROUP)
                .body("not valid yaml {{{".getBytes())
                .post("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(400);
    }

    @Test
    public void testExportContractAsOdcs() throws Exception {
        String artifactId = "testExport-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, AVRO_SCHEMA,
                ContentTypes.APPLICATION_JSON);

        String contract = odcsContract(GROUP, artifactId);

        given()
                .when()
                .header("Content-Type", "application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contract.getBytes())
                .post("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(200);

        given()
                .when()
                .pathParam("groupId", GROUP)
                .pathParam("artifactId", artifactId)
                .get("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/export")
                .then()
                .statusCode(200);
    }

    @Test
    public void testGetContractQuality() throws Exception {
        String artifactId = "testQuality-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, AVRO_SCHEMA,
                ContentTypes.APPLICATION_JSON);

        String contract = odcsContract(GROUP, artifactId);
        given()
                .when()
                .header("Content-Type", "application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contract.getBytes())
                .post("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(200);

        given()
                .when()
                .pathParam("groupId", GROUP)
                .pathParam("artifactId", artifactId)
                .queryParam("contractId", "test-contract-quality")
                .get("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/quality")
                .then()
                .statusCode(200)
                .body("overall", notNullValue());
    }

    @Test
    public void testPromoteContract() throws Exception {
        String artifactId = "testPromote-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, AVRO_SCHEMA,
                ContentTypes.APPLICATION_JSON);

        String contract = odcsContract(GROUP, artifactId);
        given()
                .when()
                .header("Content-Type", "application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contract.getBytes())
                .post("/registry/v3/groups/{groupId}/contracts")
                .then()
                .statusCode(200);

        given()
                .when()
                .contentType(CT_JSON)
                .pathParam("groupId", GROUP)
                .pathParam("artifactId", artifactId)
                .body("{\"contractId\":\"test-promote\",\"targetStage\":\"DEV\"}")
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/promote")
                .then()
                .statusCode(200)
                .body("stage", equalTo("DEV"));
    }

    @Test
    public void testPromoteInvalidStage() throws Exception {
        String artifactId = "testPromoteInvalid-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, AVRO_SCHEMA,
                ContentTypes.APPLICATION_JSON);

        given()
                .when()
                .contentType(CT_JSON)
                .pathParam("groupId", GROUP)
                .pathParam("artifactId", artifactId)
                .body("{\"contractId\":\"test\",\"targetStage\":\"INVALID\"}")
                .post("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/promote")
                .then()
                .statusCode(400);
    }

    // -- #7977 ODCS Contract Update and Delete --

    @Test
    public void testUpdateContract_ReProjects() throws Exception {
        String artifactId = "testUpdateContract-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO,
                "{\"type\":\"record\",\"name\":\"T\",\"fields\":[{\"name\":\"x\",\"type\":\"int\"}]}",
                ContentTypes.APPLICATION_JSON);

        String contractYaml = "apiVersion: v3.1.0\nkind: DataContract\nid: update-test\n"
                + "info:\n  title: Test\n  version: 1.0.0\n  status: active\n"
                + "team:\n  name: team-1\n  domain: test\n  contact: t@t.com\n"
                + "schemas:\n  - name: T\n    type: avro\n    location: " + GROUP + "/" + artifactId + ":latest\n";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contractYaml.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        String updatedYaml = contractYaml.replace("team-1", "team-2")
                .replace("1.0.0", "2.0.0");

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .pathParam("contractId", "update-test")
                .body(updatedYaml.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .put("/registry/v3/groups/{groupId}/contracts/{contractId}")
                .then().statusCode(200);

        given().when()
                .pathParam("groupId", GROUP)
                .pathParam("artifactId", artifactId)
                .get("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/metadata")
                .then().statusCode(200)
                .body("ownerTeam", equalTo("team-2"));
    }

    @Test
    public void testDeleteContract_RemovesArtifact() throws Exception {
        String artifactId = "testDeleteContract-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO,
                "{\"type\":\"record\",\"name\":\"T\",\"fields\":[{\"name\":\"x\",\"type\":\"int\"}]}",
                ContentTypes.APPLICATION_JSON);

        String contractYaml = "apiVersion: v3.1.0\nkind: DataContract\nid: delete-test\n"
                + "info:\n  title: Test\n  version: 1.0.0\n  status: active\n"
                + "schemas:\n  - name: T\n    type: avro\n    location: " + GROUP + "/" + artifactId + ":latest\n";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contractYaml.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        given().when()
                .pathParam("groupId", GROUP)
                .pathParam("contractId", "delete-test")
                .delete("/registry/v3/groups/{groupId}/contracts/{contractId}")
                .then().statusCode(204);

        given().when()
                .pathParam("groupId", GROUP)
                .pathParam("contractId", "delete-test")
                .get("/registry/v3/groups/{groupId}/contracts/{contractId}")
                .then().statusCode(404);
    }

    // -- #7976 ODCS Projection Preservation --

    @Test
    public void testOdcsProjection_ManualRulesPreserved() throws Exception {
        String artifactId = "testManualPreserved-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO,
                "{\"type\":\"record\",\"name\":\"T\",\"fields\":[{\"name\":\"x\",\"type\":\"int\"}]}",
                ContentTypes.APPLICATION_JSON);

        String contractId = "preserve-" + UUID.randomUUID();
        String contractYaml = "apiVersion: v3.1.0\nkind: DataContract\nid: " + contractId + "\n"
                + "info:\n  title: Test\n  version: 1.0.0\n  status: active\n"
                + "schemas:\n  - name: T\n    type: avro\n    location: " + GROUP + "/" + artifactId + ":latest\n"
                + "quality:\n  accuracy:\n    - name: odcs-rule\n      expression: x > 0\n      threshold: 1.0\n";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(contractYaml.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        // Add a manual rule alongside the ODCS-projected one
        given().when().contentType(CT_JSON)
                .pathParam("groupId", GROUP).pathParam("artifactId", artifactId)
                .body("{\"domainRules\":[" +
                        "{\"name\":\"odcs:" + contractId + ":odcs-rule\",\"kind\":\"CONDITION\"," +
                        "\"type\":\"CEL\",\"mode\":\"WRITE\",\"expr\":\"x > 0\"," +
                        "\"onFailure\":\"ERROR\",\"disabled\":false}," +
                        "{\"name\":\"manual-rule\",\"kind\":\"CONDITION\"," +
                        "\"type\":\"CEL\",\"mode\":\"WRITE\",\"expr\":\"x < 999\"," +
                        "\"onFailure\":\"ERROR\",\"disabled\":false}" +
                        "],\"migrationRules\":[]}")
                .put("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/ruleset")
                .then().statusCode(200);

        // Re-submit the contract with a new version to trigger re-projection
        String updatedYaml = contractYaml.replace("1.0.0", "2.0.0");
        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .pathParam("contractId", contractId)
                .body(updatedYaml.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .put("/registry/v3/groups/{groupId}/contracts/{contractId}")
                .then().statusCode(200);

        // Verify manual rule survived the re-projection
        given().when()
                .pathParam("groupId", GROUP).pathParam("artifactId", artifactId)
                .get("/registry/v3/groups/{groupId}/artifacts/{artifactId}/contract/ruleset")
                .then().statusCode(200)
                .body("domainRules.findAll { it.name == 'manual-rule' }", hasSize(1));
    }

    // -- #10767 References of contracts written through /groups/{groupId}/contracts --

    private static final String VERSION_PATH =
            "/registry/v3/groups/{groupId}/artifacts/{artifactId}/versions/{version}";

    private static final String SIMPLE_AVRO =
            "{\"type\":\"record\",\"name\":\"T\",\"fields\":[{\"name\":\"x\",\"type\":\"int\"}]}";

    private static String referencingContract(String contractId, String version, String... locations) {
        StringBuilder yaml = new StringBuilder("apiVersion: v3.1.0\nkind: DataContract\nid: " + contractId + "\n"
                + "info:\n  title: Test\n  version: " + version + "\n  status: active\nschemas:\n");
        for (int i = 0; i < locations.length; i++) {
            yaml.append("  - name: S").append(i).append("\n    type: avro\n    location: ")
                    .append(locations[i]).append("\n");
        }
        return yaml.toString();
    }

    private static JsonNode contractContent(String contractId, String version, String references)
            throws Exception {
        String content = given().when()
                .pathParam("groupId", GROUP).pathParam("artifactId", contractId).pathParam("version", version)
                .queryParam("references", references)
                .get(VERSION_PATH + "/content")
                .then().statusCode(200)
                .extract().asString();
        return new ObjectMapper(new YAMLFactory()).readTree(content);
    }

    @Test
    public void testSubmitContract_PersistsSchemaReferences() throws Exception {
        String artifactId = "testSubmitRefs-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, SIMPLE_AVRO, ContentTypes.APPLICATION_JSON);
        String contractId = "submit-refs-" + UUID.randomUUID();
        String location = GROUP + "/" + artifactId + ":latest";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(referencingContract(contractId, "1.0.0", location).getBytes(StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        given().when()
                .pathParam("groupId", GROUP).pathParam("artifactId", contractId).pathParam("version", "1.0.0")
                .get(VERSION_PATH + "/references")
                .then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].name", equalTo(location))
                .body("[0].groupId", equalTo(GROUP))
                .body("[0].artifactId", equalTo(artifactId))
                .body("[0].version", equalTo("1"));

        JsonNode dereferenced = contractContent(contractId, "1.0.0", "DEREFERENCE");
        assertEquals(location, dereferenced.at("/schemas/0/location").asText());
        assertEquals("T", dereferenced.at("/schemas/0/x-apicurio-schemaDefinition/name").asText());

        JsonNode rewritten = contractContent(contractId, "1.0.0", "REWRITE");
        assertThat(rewritten.at("/schemas/0/location").asText(),
                endsWith("/groups/" + GROUP + "/artifacts/" + artifactId + "/versions/1/content?references=REWRITE"));
    }

    @Test
    public void testUpdateContract_PersistsReferencesOfTheNewVersion() throws Exception {
        String firstArtifactId = "testUpdateRefsA-" + UUID.randomUUID();
        String secondArtifactId = "testUpdateRefsB-" + UUID.randomUUID();
        createArtifact(GROUP, firstArtifactId, ArtifactType.AVRO, SIMPLE_AVRO, ContentTypes.APPLICATION_JSON);
        createArtifact(GROUP, secondArtifactId, ArtifactType.AVRO, SIMPLE_AVRO, ContentTypes.APPLICATION_JSON);
        String contractId = "update-refs-" + UUID.randomUUID();
        String firstLocation = GROUP + "/" + firstArtifactId + ":latest";
        // No group: the contract's group is used
        String secondLocation = secondArtifactId + ":1";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(referencingContract(contractId, "1.0.0", firstLocation).getBytes(StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP).pathParam("contractId", contractId)
                .body(referencingContract(contractId, "2.0.0", secondLocation).getBytes(StandardCharsets.UTF_8))
                .put("/registry/v3/groups/{groupId}/contracts/{contractId}")
                .then().statusCode(200);

        given().when()
                .pathParam("groupId", GROUP).pathParam("artifactId", contractId).pathParam("version", "2.0.0")
                .get(VERSION_PATH + "/references")
                .then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].name", equalTo(secondLocation))
                .body("[0].groupId", equalTo(GROUP))
                .body("[0].artifactId", equalTo(secondArtifactId))
                .body("[0].version", equalTo("1"));

        // The earlier version keeps its own references
        given().when()
                .pathParam("groupId", GROUP).pathParam("artifactId", contractId).pathParam("version", "1.0.0")
                .get(VERSION_PATH + "/references")
                .then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].artifactId", equalTo(firstArtifactId));

        JsonNode dereferenced = contractContent(contractId, "2.0.0", "DEREFERENCE");
        assertEquals("T", dereferenced.at("/schemas/0/x-apicurio-schemaDefinition/name").asText());
    }

    @Test
    public void testSubmitContract_SkipsUnresolvableLocations() throws Exception {
        String artifactId = "testUnresolvableRefs-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, SIMPLE_AVRO, ContentTypes.APPLICATION_JSON);
        String contractId = "unresolvable-refs-" + UUID.randomUUID();
        String missingArtifact = GROUP + "/missing-" + UUID.randomUUID() + ":latest";
        String missingVersion = GROUP + "/" + artifactId + ":99";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(referencingContract(contractId, "1.0.0", missingArtifact, missingVersion)
                        .getBytes(StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        given().when()
                .pathParam("groupId", GROUP).pathParam("artifactId", contractId).pathParam("version", "1.0.0")
                .get(VERSION_PATH + "/references")
                .then().statusCode(200)
                .body("$", hasSize(0));

        JsonNode dereferenced = contractContent(contractId, "1.0.0", "DEREFERENCE");
        assertEquals(missingArtifact, dereferenced.at("/schemas/0/location").asText());
        assertTrue(dereferenced.at("/schemas/0/x-apicurio-schemaDefinition").isMissingNode());
    }

    @Test
    public void testSubmitContract_SkipsLocationsThatNameNoValidBranch() throws Exception {
        String artifactId = "testInvalidBranchRefs-" + UUID.randomUUID();
        createArtifact(GROUP, artifactId, ArtifactType.AVRO, SIMPLE_AVRO, ContentTypes.APPLICATION_JSON);
        String contractId = "invalid-branch-refs-" + UUID.randomUUID();
        String emptyBranch = GROUP + "/" + artifactId + ":branch=";
        String url = "https://example.com/order.avsc";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", GROUP)
                .body(referencingContract(contractId, "1.0.0", emptyBranch, url)
                        .getBytes(StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        given().when()
                .pathParam("groupId", GROUP).pathParam("artifactId", contractId).pathParam("version", "1.0.0")
                .get(VERSION_PATH + "/references")
                .then().statusCode(200)
                .body("$", hasSize(0));
    }

    @Test
    public void testSubmitContract_ResolvesGrouplessLocationsInTheDefaultGroup() throws Exception {
        String artifactId = "testDefaultGroupRefs-" + UUID.randomUUID();
        createArtifact("default", artifactId, ArtifactType.AVRO, SIMPLE_AVRO, ContentTypes.APPLICATION_JSON);
        String contractId = "default-group-refs-" + UUID.randomUUID();
        String location = artifactId + ":1";

        given().when().contentType("application/x-yaml")
                .pathParam("groupId", "default")
                .body(referencingContract(contractId, "1.0.0", location).getBytes(StandardCharsets.UTF_8))
                .post("/registry/v3/groups/{groupId}/contracts")
                .then().statusCode(200);

        given().when()
                .pathParam("groupId", "default").pathParam("artifactId", contractId)
                .pathParam("version", "1.0.0")
                .get(VERSION_PATH + "/references")
                .then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].name", equalTo(location))
                .body("[0].artifactId", equalTo(artifactId))
                .body("[0].version", equalTo("1"));
    }
}
