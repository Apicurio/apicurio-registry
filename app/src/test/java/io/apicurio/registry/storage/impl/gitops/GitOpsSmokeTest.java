package io.apicurio.registry.storage.impl.gitops;

import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.storage.dto.SearchFilter;
import io.apicurio.registry.storage.dto.OrderBy;
import io.apicurio.registry.storage.dto.OrderDirection;
import io.apicurio.registry.storage.dto.PeerDto;
import io.apicurio.registry.storage.error.ReadOnlyStorageException;
import io.apicurio.registry.storage.util.GitopsTestProfile;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.util.JsonObjectMapper;
import io.apicurio.registry.util.YAMLObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static io.restassured.RestAssured.get;
import static io.restassured.RestAssured.given;
import static java.util.Objects.requireNonNull;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@TestProfile(GitopsTestProfile.class)
public class GitOpsSmokeTest {

    @Inject
    @Current
    RegistryStorage storage;

    @Test
    void smokeTest() throws Exception {
        var testRepository = GitTestRepositoryManager.getTestRepository();

        // --- Load smoke01: OpenAPI artifact with rules ---
        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        // Verify storage is ready after first load
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> assertTrue(storage.isReady()));

        // Global rules
        assertEquals(Set.of(RuleType.VALIDITY), Set.copyOf(storage.getGlobalRules()));
        assertEquals("FULL", storage.getGlobalRule(RuleType.VALIDITY).getConfiguration());

        // Groups
        assertEquals(Set.of("foo"), Set.copyOf(storage.getGroupIds(10)));
        var groupMeta = storage.getGroupMetaData("foo");
        assertEquals("Test group foo", groupMeta.getDescription());

        // Artifact metadata
        var artifactMeta = storage.getArtifactMetaData("foo", "petstore");
        assertEquals("petstore", artifactMeta.getArtifactId());
        assertEquals("OPENAPI", artifactMeta.getArtifactType());
        var search = storage.searchArtifacts(Set.of(SearchFilter.ofGroupId("foo"),
                SearchFilter.ofStructure("openapi:operation:listpets")), OrderBy.artifactId,
                OrderDirection.asc, 0, 10, false);
        assertEquals(1, search.getCount());
        assertEquals("petstore", search.getArtifacts().get(0).getArtifactId());

        // Artifact rules
        assertEquals(Set.of(RuleType.COMPATIBILITY), Set.copyOf(storage.getArtifactRules("foo", "petstore")));
        assertEquals("BACKWARD",
                storage.getArtifactRule("foo", "petstore", RuleType.COMPATIBILITY).getConfiguration());

        // Artifact version content
        var version = storage.getArtifactVersionContent("foo", "petstore", "1");
        assertEquals("1", storage.getBranchTip(new GA("foo", "petstore"), BranchId.LATEST,
                RegistryStorage.RetrievalBehavior.SKIP_DISABLED_LATEST).getRawVersionId());
        assertNotNull(version.getContent());
        assertNotNull(version.getGlobalId());
        assertNotNull(version.getContentId());
        // Verify content matches the source file (YAML content is preserved as YAML)
        var expectedContent = loadFile("git/smoke01/content/petstore-1.0.0.yaml");
        assertEquals(YAMLObjectMapper.YAML_MAPPER.readTree(expectedContent.bytes()),
                YAMLObjectMapper.YAML_MAPPER.readTree(version.getContent().bytes()));

        // Peers
        var peers = storage.getPeers();
        assertEquals(1, peers.size());
        var peer = peers.get(0);
        assertEquals("eu-registry", peer.getPeerId());
        assertEquals("https://registry.eu.example.com", peer.getUrl());
        assertEquals("EU registry", peer.getName());
        assertTrue(peer.isEnabled());
        assertEquals("eu-registry", peer.getCredentialSecretRef());

        // The peer management API serves the declarative peers and rejects writes as read-only
        get("/apis/registry/v3/admin/peers")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("peers[0].peerId", equalTo("eu-registry"))
                .body("peers[0].url", equalTo("https://registry.eu.example.com"))
                .body("peers[0].credentialSecretRef", equalTo("eu-registry"));
        given().contentType(ContentType.JSON)
                .body(Map.of("peerId", "rest-peer", "url", "https://rest.example.com"))
                .post("/apis/registry/v3/admin/peers")
                .then()
                .statusCode(409)
                .body("name", equalTo("ReadOnlyStorageException"));

        // --- Load smoke02: Different artifact, no rules ---
        testRepository.load("git/smoke02");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertEquals(Set.of("person", "user"), withContext(() -> storage.getArtifactIds(10)));
        });

        // Global rules cleared
        assertEquals(Set.of(), Set.copyOf(storage.getGlobalRules()));

        // Groups switched
        assertEquals(Set.of("bar"), Set.copyOf(storage.getGroupIds(10)));

        // Artifact rules cleared
        assertEquals(Set.of(), Set.copyOf(storage.getArtifactRules("bar", "person")));

        // Content of new artifact
        version = storage.getArtifactVersionContent("bar", "person", "1");
        assertNotNull(version.getContent());
        var personContent = loadFile("git/smoke02/content/Person.json");
        assertEquals(JsonObjectMapper.MAPPER.readTree(personContent.bytes()),
                JsonObjectMapper.MAPPER.readTree(version.getContent().bytes()));

        // Artifact type auto-detected from .avsc extension (no artifactType in YAML)
        assertEquals("AVRO", storage.getArtifactMetaData("bar", "user").getArtifactType());

        // Peers removed (omitted/empty peers list wipes the previously loaded peer)
        assertEquals(Set.of(), Set.copyOf(storage.getPeers()));

        // --- Load data without registry config → rejected by safety check, smoke02 data preserved ---
        testRepository.load("git/invalid-content-ref");
        await().pollDelay(Duration.ofSeconds(5)).untilAsserted(() -> {
            // Previous data should still be served because the failed load does not cause a swap
            assertEquals(Set.of("person", "user"), withContext(() -> storage.getArtifactIds(10)));
        });

        // --- Load data with an invalid peer (reserved id "local") → rejected by PeerValidator,
        // smoke02 data preserved ---
        testRepository.load("git/peers-invalid");

        // Wait for the status endpoint to actually report the rejection of this specific
        // revision. Checking only that the previous data is still served is not enough: that
        // state is already true before the invalid commit is even processed, so a slow poll
        // could pass without ever proving the invalid revision was rejected. The polling status
        // model does not expose a per-error revision/commit id (an ERROR status keeps the
        // *previous successful* sync's source marker, not the rejected one), so the specific
        // error detail below is the strongest available correlation.
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors", hasSize(1))
                    .body("errors[0].detail", containsString("Peer id 'local' is reserved."));
        });

        // Previous data should still be served because the failed load does not cause a swap
        assertEquals(Set.of("person", "user"), withContext(() -> storage.getArtifactIds(10)));
        assertEquals(Set.of(), Set.copyOf(storage.getPeers()));

        // Admin writes against this read-only storage are rejected with a 409-mapped exception
        assertThrows(ReadOnlyStorageException.class,
                () -> storage.createPeer(PeerDto.builder().peerId("rejected").url("https://example.com").build()));

        // --- Load empty: Everything cleared (proves the system recovers after invalid data) ---
        testRepository.load("git/empty");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertEquals(Set.of(), withContext(() -> storage.getArtifactIds(10)));
        });
        assertEquals(Set.of(), Set.copyOf(storage.getPeers()));

        // Still ready (empty is a valid state after initial load)
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> assertTrue(storage.isReady()));
    }

    @Test
    void validityRuleViolationPreventsLoad() throws Exception {
        assertRuleViolationPreventsLoad("git/rule-violation", "VALIDITY");
    }

    @Test
    void compatibilityRuleViolationPreventsLoad() throws Exception {
        assertRuleViolationPreventsLoad("git/rule-violation-compatibility", "COMPATIBILITY");
    }

    @Test
    void integrityRuleViolationPreventsLoad() throws Exception {
        assertRuleViolationPreventsLoad("git/rule-violation-integrity", "INTEGRITY");
    }

    private void assertRuleViolationPreventsLoad(String violationDataPath, String expectedRuleType)
            throws Exception {
        var testRepository = GitTestRepositoryManager.getTestRepository();

        // First load valid data
        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        // Load data that violates the rule — should fail validation
        testRepository.load(violationDataPath);
        await().pollDelay(Duration.ofSeconds(5)).untilAsserted(() -> {
            // Previous data should still be served (validation failure prevents swap)
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        // Verify status shows ERROR with the expected rule type
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors", hasSize(1))
                    .body("errors[0].detail", containsString("Rule " + expectedRuleType + " violation"));
        });
    }

    @Test
    void peerReloadUpdatesFieldsAndOmittedEnabledDefaultsToTrue() throws Exception {
        var testRepository = GitTestRepositoryManager.getTestRepository();

        // Each wait asserts the whole peer from one read, so a snapshot left by an earlier load
        // cannot satisfy it.
        testRepository.load("git/peers-update-1");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            var peers = storage.getPeers();
            assertEquals(1, peers.size());
            var before = peers.get(0);
            assertEquals("update-test-peer", before.getPeerId());
            assertEquals("https://before.example.com", before.getUrl());
            assertEquals("Before Update", before.getName());
            assertFalse(before.isEnabled());
            assertEquals("before-cred", before.getCredentialSecretRef());
        });

        // Reload the same peer id with different field values and enabled omitted entirely.
        testRepository.load("git/peers-update-2");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            var peers = storage.getPeers();
            assertEquals(1, peers.size());
            var after = peers.get(0);
            assertEquals("update-test-peer", after.getPeerId());
            assertEquals("https://after.example.com", after.getUrl());
            assertEquals("After Update", after.getName());
            // enabled is omitted in this load; it must default to true fresh, not carry over the
            // previous load's explicit enabled: false.
            assertTrue(after.isEnabled());
            assertEquals("after-cred", after.getCredentialSecretRef());
        });
    }

    @Test
    void peerWithAnAddressTheOutboundPolicyRefusesIsRejected() throws Exception {
        var testRepository = GitTestRepositoryManager.getTestRepository();

        // Plain http is refused unless apicurio.federation.peer.insecure-http.enabled is set, which
        // this profile does not do. The admin API refuses the same url, so a declarative peer must
        // not be a way around the policy.
        testRepository.load("git/peers-insecure");

        // The detail only exists for this revision, so it cannot be satisfied by an earlier error.
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors", hasSize(1))
                    .body("errors[0].detail", containsString(
                            "Plain http requires apicurio.federation.peer.insecure-http.enabled=true."));
        });
        assertTrue(storage.getPeers().stream().noneMatch(peer -> "insecure-peer".equals(peer.getPeerId())));
    }

    @Test
    void validatedUpToSkipsIncompatibleVersions() throws Exception {
        var testRepository = GitTestRepositoryManager.getTestRepository();

        // Load data with incompatible v1->v2 but validatedUpTo="2" skips that check.
        // Only v2->v3 is validated (v3 adds optional field = backward compatible).
        testRepository.load("git/rule-validated-up-to");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("compat-test"), withContext(() -> storage.getArtifactIds(10)));
        });

        // All 3 versions should be loaded
        var v1 = storage.getArtifactVersionContent("testgroup", "compat-test", "1");
        var v3 = storage.getArtifactVersionContent("testgroup", "compat-test", "3");
        assertNotNull(v1.getContent());
        assertNotNull(v3.getContent());
    }

    @Test
    void typeMismatchAcrossVersionsIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/type-mismatch");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("resolves to GRAPHQL, but the artifact type is AVRO"));
        });
    }

    @Test
    void unknownExtensionProducesActionableError() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/unknown-extension");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("Cannot determine the artifact type"))
                    .body("errors[0].detail", containsString("schema.txt"));
        });
    }

    @Test
    void explicitArtifactTypeWinsOverExtension() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/explicit-type-wins");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("avro-in-json"), withContext(() -> storage.getArtifactIds(10)));
        });

        assertEquals("AVRO", storage.getArtifactMetaData("default", "avro-in-json").getArtifactType());
    }

    @Test
    void ambiguousExtensionFallsBackToContentDetection() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/ambiguous-extension");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("openapi-yaml"), withContext(() -> storage.getArtifactIds(10)));
        });

        assertEquals("OPENAPI", storage.getArtifactMetaData("default", "openapi-yaml").getArtifactType());
    }

    @Test
    void defaultGroupIsImplicitWithoutGroupFile() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "artifact-default.registry.yaml", """
                        $type: artifact-v1
                        groupId: default
                        artifactId: implicit-default-art
                        artifactType: JSON
                        """
        ));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("implicit-default-art"), withContext(() -> storage.getArtifactIds(10)));
        });

        var meta = storage.getArtifactMetaData("default", "implicit-default-art");
        assertNotNull(meta);
        assertEquals("JSON", meta.getArtifactType());
    }

    @Test
    void defaultGroupFileConfiguresMetadataAndRules() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        description: Configured default group
                        labels:
                          env: prod
                        rules:
                          - ruleType: VALIDITY
                            config: FULL
                        """,
                "content/valid.json", """
                        {"type": "object", "properties": {"id": {"type": "string"}}}
                        """,
                "artifact-default.registry.yaml", """
                        $type: artifact-v1
                        groupId: default
                        artifactId: valid-default-art
                        artifactType: JSON
                        versions:
                          - version: '1'
                            content: content/valid.json
                        """
        ));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("valid-default-art"), withContext(() -> storage.getArtifactIds(10)));
        });

        var groupMeta = withContext(() -> storage.getGroupMetaData("default"));
        assertNotNull(groupMeta);
        assertEquals("Configured default group", groupMeta.getDescription());
        assertTrue(groupMeta.getLabels().entrySet().containsAll(Map.of("env", "prod").entrySet()));
        assertEquals(Set.of(RuleType.VALIDITY), Set.copyOf(withContext(() -> storage.getGroupRules("default"))));
        assertEquals("FULL", withContext(() -> storage.getGroupRule("default", RuleType.VALIDITY)).getConfiguration());

        get("/apis/registry/v3/groups/default")
                .then()
                .statusCode(200)
                .body("groupId", equalTo("default"))
                .body("description", equalTo("Configured default group"));

        get("/apis/registry/v3/groups/default/rules")
                .then()
                .statusCode(200)
                .body("", hasSize(1))
                .body("[0]", equalTo("VALIDITY"));

        // Verify rule enforcement rejects invalid content on the configured default group
        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        description: Configured default group
                        rules:
                          - ruleType: VALIDITY
                            config: FULL
                        """,
                "content/invalid.json", "{ not valid json",
                "artifact-default.registry.yaml", """
                        $type: artifact-v1
                        groupId: default
                        artifactId: invalid-default-art
                        artifactType: JSON
                        versions:
                          - version: '1'
                            content: content/invalid.json
                        """
        ));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("Rule VALIDITY violation"));
        });
        assertEquals(Set.of("valid-default-art"), withContext(() -> storage.getArtifactIds(10)));
    }

    @Test
    void defaultGroupFileWithoutArtifactsIsLoaded() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        description: Default group without artifacts
                        labels:
                          tier: base
                        rules:
                          - ruleType: VALIDITY
                            config: SYNTAX_ONLY
                        """
        ));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            get("/apis/registry/v3/groups/default")
                    .then()
                    .statusCode(200)
                    .body("groupId", equalTo("default"))
                    .body("description", equalTo("Default group without artifacts"))
                    .body("labels.tier", equalTo("base"));
        });

        get("/apis/registry/v3/groups/default/rules")
                .then()
                .statusCode(200)
                .body("", hasSize(1))
                .body("[0]", equalTo("VALIDITY"));

        get("/apis/registry/v3/search/groups?groupId=default")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("groups[0].groupId", equalTo("default"));
    }

    @Test
    void defaultGroupFileWithOwnerIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        // First load valid data so we can verify no swap occurs on failure
        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        description: Default group with owner
                        owner: alice
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("The default group cannot have an owner."));
        });
    }

    @Test
    void defaultGroupFileWithArtifactsTypeIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        artifactsType: OPENAPI
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("The default group cannot specify artifactsType."));
        });
    }

    @Test
    void duplicateDefaultGroupFileIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default-1.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        description: First default group file
                        """,
                "group-default-2.registry.yaml", """
                        $type: group-v1
                        groupId: DEFAULT
                        description: Second default group file
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors", hasSize(1))
                    .body("errors[0].detail", containsString("Multiple groups with ID default found"));
        });
    }

    @Test
    void defaultGroupFileWithBlankOwnerOrArtifactsTypeIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        owner: ""
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("The default group cannot have an owner."));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-default.registry.yaml", """
                        $type: group-v1
                        groupId: default
                        artifactsType: "   "
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("The default group cannot specify artifactsType."));
        });
    }

    @Test
    void groupFileWithBlankGroupIdIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "group-blank.registry.yaml", """
                        $type: group-v1
                        groupId: "   "
                        description: Group with blank ID
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("Group file must specify a non-empty groupId"));
        });
    }

    @Test
    void artifactWithoutVersionsAndExplicitTypeIsAccepted() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "artifact-meta-only.registry.yaml", """
                        $type: artifact-v1
                        groupId: default
                        artifactId: metadata-only-art
                        artifactType: OPENAPI
                        description: An artifact with no versions
                        """
        ));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("metadata-only-art"), withContext(() -> storage.getArtifactIds(10)));
        });

        var meta = storage.getArtifactMetaData("default", "metadata-only-art");
        assertNotNull(meta);
        assertEquals("OPENAPI", meta.getArtifactType());
        assertEquals("An artifact with no versions", meta.getDescription());
    }

    @Test
    void artifactWithoutVersionsAndWithoutTypeIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        // First load valid data
        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "artifact-invalid.registry.yaml", """
                        $type: artifact-v1
                        groupId: default
                        artifactId: no-type-no-versions
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            // Previous data should still be served
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("artifactType is required when there are no versions"));
        });
    }

    @Test
    void metadataOnlyArtifactWithInvalidTypeIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        // First load valid data
        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "artifact-invalid-type.registry.yaml", """
                        $type: artifact-v1
                        groupId: default
                        artifactId: invalid-type-art
                        artifactType: NOT_A_REAL_TYPE
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            // Previous data should still be served
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("invalid artifactType 'NOT_A_REAL_TYPE'"));
        });
    }

    @Test
    void emptyContentFileIsRejected() throws Exception {
        final var testRepository = GitTestRepositoryManager.getTestRepository();

        // First load valid data
        testRepository.load("git/smoke01");
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        testRepository.commitFiles(Map.of(
                "registry.registry.yaml", """
                        $type: registry-v1
                        registryId: test
                        """,
                "content/empty.json", "",
                "artifact-empty.registry.yaml", """
                        $type: artifact-v1
                        groupId: default
                        artifactId: empty-content-art
                        versions:
                          - version: '1'
                            content: content/empty.json
                        """
        ));

        await().pollDelay(Duration.ofSeconds(3)).untilAsserted(() -> {
            // Previous data should still be served
            assertEquals(Set.of("petstore"), withContext(() -> storage.getArtifactIds(10)));
        });

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            get("/apis/registry/v3/admin/gitops/status")
                    .then()
                    .statusCode(200)
                    .body("syncState", equalTo("ERROR"))
                    .body("errors[0].detail", containsString("Empty content is not allowed"));
        });
    }

    @ActivateRequestContext
    public <T> T withContext(Supplier<T> supplier) {
        return supplier.get();
    }

    private ContentHandle loadFile(String path) {
        try {
            var fullPath = Path.of(
                    requireNonNull(Thread.currentThread().getContextClassLoader().getResource(path)).toURI());
            return ContentHandle.create(Files.readAllBytes(fullPath));
        } catch (IOException | URISyntaxException ex) {
            throw new RuntimeException(ex);
        }
    }
}
