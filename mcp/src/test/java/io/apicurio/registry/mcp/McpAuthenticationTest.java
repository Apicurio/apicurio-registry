package io.apicurio.registry.mcp;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration test that verifies MCP server authentication works correctly
 * with OAuth2/OIDC authentication against Keycloak.
 * <p>
 * This test starts both Keycloak and Registry containers, configures the
 * MCP server to authenticate with Registry using OAuth2 client credentials,
 * and verifies that authenticated requests succeed.
 * <p>
 * This test requires Docker to be running: it starts Keycloak and a released
 * Registry image via Testcontainers.
 */
@QuarkusTest
@TestProfile(McpAuthTestProfile.class)
public class McpAuthenticationTest {

    private static final Logger log = LoggerFactory.getLogger(McpAuthenticationTest.class);

    @Inject
    RegistryService registryService;

    @Inject
    Utils utils;

    @Inject
    ClientCredentialsStartupCheck startupCheck;

    @Test
    public void testStartupCheckAcceptsRightSecret() {
        // The check already ran at startup (otherwise this test would not run); run it again explicitly.
        assertDoesNotThrow(startupCheck::verify);
    }

    @Test
    public void testStartupCheckRejectsWrongSecretFromKeycloak() {
        String endpoint = AuthTestContainersManager.sharedTokenEndpoint();
        String wrongSecret = "definitely-wrong-secret";
        var check = ClientCredentialsStartupCheckTest.newCheck(true, endpoint,
                AuthTestContainersManager.ADMIN_CLIENT_ID, wrongSecret);

        var e = assertThrows(IllegalStateException.class, check::verify);

        assertEquals("Failed to obtain an OAuth2 token from " + endpoint + " for client 'admin-client': "
                + "HTTP 401 (unauthorized_client: Invalid client or Invalid client credentials). "
                + "Check APICURIO_MCP_AUTH_CLIENT_ID and APICURIO_MCP_AUTH_CLIENT_SECRET.", e.getMessage());
        assertFalse(e.getMessage().contains(wrongSecret));
    }

    @Test
    public void testOAuth2AuthenticationGetServerInfo() {
        // The RegistryService should be able to connect to the Registry
        // using OAuth2 authentication configured via the test profile
        var serverInfo = registryService.getServerInfo();

        assertNotNull(serverInfo, "Server info should not be null");
        assertNotNull(serverInfo.getVersion(), "Server version should not be null");

        log.info("Successfully authenticated with OAuth2. Server info: {}", utils.toPrettyJson(serverInfo));
    }

    @Test
    public void testOAuth2AuthenticationListGroups() {
        // Listing groups requires authentication. Page through them one at a time, so the paging
        // added for #10641 is checked against a real registry and not only against a mock.
        String prefix = "mcp-auth-paging-" + System.currentTimeMillis() + "-";
        List<String> created = List.of(prefix + "a", prefix + "b");
        try {
            for (String groupId : created) {
                registryService.createGroup(groupId, null, null);
            }

            List<String> listed = new ArrayList<>();
            String token = null;
            int pages = 0;
            Integer count;
            do {
                var page = registryService.listGroups("asc", "groupId", token, 1);
                assertEquals(1, page.results().size(), "every page holds exactly one group");
                count = page.count();
                page.results().forEach(g -> listed.add(g.getGroupId()));
                token = page.pageToken();
                pages++;
            } while (token != null && pages < 1000);

            assertEquals(count, pages, "one page per group");
            assertEquals(count, listed.size());
            assertEquals(listed.size(), new HashSet<>(listed).size(), "no group is listed twice");
            assertTrue(listed.containsAll(created), "created groups are listed: " + listed);

            log.info("Successfully paged through {} groups with OAuth2 authentication", listed.size());
        } finally {
            for (String groupId : created) {
                try {
                    registryService.deleteGroup(groupId);
                } catch (Exception e) {
                    log.warn("Failed to clean up test group {}", groupId, e);
                }
            }
        }
    }

    @Test
    public void testOAuth2AuthenticationCreateAndListGroup() {
        // Test creating a group - this requires write permissions (admin role)
        String testGroupId = "mcp-auth-test-group-" + System.currentTimeMillis();

        try {
            var createdGroup = registryService.createGroup(testGroupId, "Test group for MCP authentication", null);

            assertNotNull(createdGroup, "Created group should not be null");
            assertNotNull(createdGroup.getGroupId(), "Group ID should not be null");

            log.info("Successfully created group with OAuth2 authentication: {}", createdGroup.getGroupId());

            // Verify we can retrieve the group metadata
            var groupMetadata = registryService.getGroupMetadata(testGroupId);
            assertNotNull(groupMetadata, "Group metadata should not be null");

            log.info("Successfully retrieved group metadata: {}", utils.toPrettyJson(groupMetadata));
        } finally {
            try {
                registryService.deleteGroup(testGroupId);
            } catch (Exception e) {
                log.warn("Failed to clean up test group {}", testGroupId, e);
            }
        }
    }

    @Test
    public void testOAuth2AuthenticationSchemaCompatibility() {
        String testGroupId = "mcp-auth-test-group-compat-" + System.currentTimeMillis();
        String testArtifactId = "mcp-auth-test-artifact-compat-" + System.currentTimeMillis();
        
        try {
            // Ensure group exists
            registryService.createGroup(testGroupId, "Test group for schema compatibility", null);
            
            // Create an artifact
            String initialSchema = "{\"$schema\": \"http://json-schema.org/draft-07/schema#\", \"type\": \"object\", \"properties\": {\"id\": {\"type\": \"string\"}}}";
            registryService.createArtifact(testGroupId, testArtifactId, "JSON", "Test Artifact", "Description", null);
            
            // Create first version to set initial schema
            registryService.createVersion(testGroupId, testArtifactId, "1.0.0", "application/json", initialSchema, "Test Version", "Initial version", null, false);

            // Add a compatibility rule to the artifact to enforce BACKWARD compatibility
            registryService.createArtifactRule(testGroupId, testArtifactId, "COMPATIBILITY", "BACKWARD");
            
            // Test compatibility (Happy Path). Re-submitting the schema unchanged produces no
            // differences at all, so it is guaranteed to satisfy the BACKWARD rule. Note that
            // *adding* a property is NOT compatible here -- Apicurio's JSON Schema diff reports
            // it as "Object type property schemas narrowed at /propertySchemasAdded".
            String result = registryService.testSchemaRules(testGroupId, testArtifactId, initialSchema, "application/json");

            assertEquals("Schema is valid and compatible.", result);
            log.info("Schema compatibility happy path result: {}", result);

            // Test compatibility (Failure Path)
            // Flip `id` from string to integer to break BACKWARD compatibility
            String incompatibleSchema = "{\"$schema\": \"http://json-schema.org/draft-07/schema#\", \"type\": \"object\", \"properties\": {\"id\": {\"type\": \"integer\"}}}";
            String negativeResult = registryService.testSchemaRules(testGroupId, testArtifactId, incompatibleSchema, "application/json");

            assertTrue(negativeResult.startsWith("Schema rules check failed: "),
                    "Result should report a rule violation, but was: " + negativeResult);
            // The registry image is latest-release, so assert on where the change is, not on how the
            // JSON Schema compatibility checker words it: that changed in 3.4 ("Subschema type
            // changed at /properties/id" became "The declared 'type' of the schema was changed. at
            // /properties/id/type").
            assertTrue(negativeResult.contains(" at /properties/id"),
                    "Result should name the incompatible change to the 'id' property, but was: " + negativeResult);
            log.info("Schema compatibility failure path result: {}", negativeResult);
        } finally {
            try {
                registryService.deleteGroup(testGroupId);
            } catch (Exception e) {
                log.warn("Failed to clean up test group {}", testGroupId, e);
            }
        }
    }
}
