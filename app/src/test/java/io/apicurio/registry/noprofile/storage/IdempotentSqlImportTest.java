package io.apicurio.registry.noprofile.storage;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.metrics.health.liveness.PersistenceExceptionLivenessCheck;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.error.ArtifactNotFoundException;
import io.apicurio.registry.storage.error.CommentAlreadyExistsException;
import io.apicurio.registry.storage.error.ContractRuleAlreadyExistsException;
import io.apicurio.registry.storage.error.GroupNotFoundException;
import io.apicurio.registry.storage.error.RuleAlreadyExistsException;
import io.apicurio.registry.storage.error.VersionNotFoundException;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.types.RuleType;
import io.apicurio.registry.utils.impexp.v3.ArtifactRuleEntity;
import io.apicurio.registry.utils.impexp.v3.CommentEntity;
import io.apicurio.registry.utils.impexp.v3.ContractRuleEntity;
import io.apicurio.registry.utils.impexp.v3.GlobalRuleEntity;
import io.apicurio.registry.utils.impexp.v3.GroupRuleEntity;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@QuarkusTest
public class IdempotentSqlImportTest extends AbstractResourceTestBase {

    private static final String GROUP_ID = "IdempotentSqlImportTestGroup";
    private static final String ARTIFACT_ID = "IdempotentSqlImportTestArtifact";

    @Inject
    @Current
    RegistryStorage storage;

    @Inject
    PersistenceExceptionLivenessCheck livenessCheck;

    @Override
    @BeforeEach
    public void beforeEach() throws Exception {
        super.beforeEach();
        storage.deleteAllUserData();
        storage.deleteGlobalRules();
    }

    @AfterEach
    void afterEach() {
        storage.deleteAllUserData();
        storage.deleteGlobalRules();
    }

    @Test
    void duplicateRuleCommentAndContractRuleImportsThrowIgnoredExceptionsWithoutAffectingLiveness()
            throws Exception {
        HealthCheckResponse initialHealth = livenessCheck.call();
        assertEquals(HealthCheckResponse.Status.UP, initialHealth.getStatus());
        long initialErrorCount = errorCount(initialHealth);

        createArtifact(GROUP_ID, ARTIFACT_ID, ArtifactType.JSON, "{\"type\":\"object\"}",
                ContentTypes.APPLICATION_JSON);
        long globalId = ((Number) given()
                .when()
                .get("/registry/v3/groups/" + GROUP_ID + "/artifacts/" + ARTIFACT_ID + "/versions/1")
                .then()
                .statusCode(200)
                .extract()
                .path("globalId")).longValue();

        // 1. Global rule re-import
        GlobalRuleEntity globalRule = GlobalRuleEntity.builder()
                .ruleType(RuleType.VALIDITY)
                .configuration("FULL")
                .build();
        storage.importGlobalRule(globalRule);
        assertThrows(RuleAlreadyExistsException.class, () -> storage.importGlobalRule(globalRule));

        // 2. Group rule re-import & missing group
        GroupRuleEntity groupRule = GroupRuleEntity.builder()
                .groupId(GROUP_ID)
                .type(RuleType.VALIDITY)
                .configuration("SYNTAX_ONLY")
                .build();
        storage.importGroupRule(groupRule);
        assertThrows(RuleAlreadyExistsException.class, () -> storage.importGroupRule(groupRule));
        GroupRuleEntity missingGroupRule = GroupRuleEntity.builder()
                .groupId("missing-group-11801")
                .type(RuleType.VALIDITY)
                .configuration("FULL")
                .build();
        assertThrows(GroupNotFoundException.class, () -> storage.importGroupRule(missingGroupRule));

        // 3. Artifact rule re-import & missing artifact
        ArtifactRuleEntity artifactRule = ArtifactRuleEntity.builder()
                .groupId(GROUP_ID)
                .artifactId(ARTIFACT_ID)
                .type(RuleType.COMPATIBILITY)
                .configuration("BACKWARD")
                .build();
        storage.importArtifactRule(artifactRule);
        assertThrows(RuleAlreadyExistsException.class, () -> storage.importArtifactRule(artifactRule));
        ArtifactRuleEntity missingArtifactRule = ArtifactRuleEntity.builder()
                .groupId(GROUP_ID)
                .artifactId("missing-artifact-11801")
                .type(RuleType.COMPATIBILITY)
                .configuration("BACKWARD")
                .build();
        assertThrows(ArtifactNotFoundException.class, () -> storage.importArtifactRule(missingArtifactRule));

        // 4. Comment re-import & missing version
        CommentEntity comment = CommentEntity.builder()
                .commentId("comment-11801")
                .globalId(globalId)
                .owner("tester")
                .createdOn(System.currentTimeMillis())
                .value("first comment")
                .build();
        storage.importComment(comment);
        assertThrows(CommentAlreadyExistsException.class, () -> storage.importComment(comment));
        long missingCommentCreatedOn = System.currentTimeMillis();
        CommentEntity missingComment = CommentEntity.builder()
                .commentId("comment-missing-version")
                .globalId(999999999L)
                .owner("tester")
                .createdOn(missingCommentCreatedOn)
                .value("orphan comment")
                .build();
        assertThrows(VersionNotFoundException.class, () -> storage.importComment(missingComment));

        // 5. Contract rule re-import (artifact-scoped, version-scoped, and missing version)
        ContractRuleEntity artifactContractRule = ContractRuleEntity.builder()
                .groupId(GROUP_ID)
                .artifactId(ARTIFACT_ID)
                .globalId(null)
                .ruleCategory("DOMAIN")
                .orderIndex(0)
                .ruleName("artifact-rule-11801")
                .kind("CONDITION")
                .ruleType("CEL")
                .mode("WRITE")
                .expr("true")
                .disabled(false)
                .build();
        storage.importContractRule(artifactContractRule);
        assertThrows(ContractRuleAlreadyExistsException.class,
                () -> storage.importContractRule(artifactContractRule));

        ContractRuleEntity versionContractRule = ContractRuleEntity.builder()
                .groupId(GROUP_ID)
                .artifactId(ARTIFACT_ID)
                .globalId(globalId)
                .ruleCategory("DOMAIN")
                .orderIndex(0)
                .ruleName("version-rule-11801")
                .kind("CONDITION")
                .ruleType("CEL")
                .mode("WRITE")
                .expr("true")
                .disabled(false)
                .build();
        storage.importContractRule(versionContractRule);
        assertThrows(ContractRuleAlreadyExistsException.class,
                () -> storage.importContractRule(versionContractRule));

        ContractRuleEntity missingContractRule = ContractRuleEntity.builder()
                .groupId(GROUP_ID)
                .artifactId(ARTIFACT_ID)
                .globalId(999999999L)
                .ruleCategory("DOMAIN")
                .orderIndex(0)
                .ruleName("orphan-rule-11801")
                .kind("CONDITION")
                .ruleType("CEL")
                .mode("WRITE")
                .expr("true")
                .disabled(false)
                .build();
        assertThrows(VersionNotFoundException.class, () -> storage.importContractRule(missingContractRule));

        // Verify none of the mapped exceptions tripped persistence liveness
        HealthCheckResponse finalHealth = livenessCheck.call();
        assertEquals(HealthCheckResponse.Status.UP, finalHealth.getStatus());
        assertEquals(initialErrorCount, errorCount(finalHealth));
    }

    private static long errorCount(HealthCheckResponse response) {
        return ((Number) response.getData().orElseThrow().get("errorCount")).longValue();
    }
}
