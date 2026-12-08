package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.rest.client.models.CreateGroup;
import io.apicurio.registry.rest.client.models.CreateRule;
import io.apicurio.registry.rest.client.models.GroupMetaData;
import io.apicurio.registry.rest.client.models.ProblemDetails;
import io.apicurio.registry.rest.client.models.Rule;
import io.apicurio.registry.rest.client.models.RuleType;
import io.apicurio.registry.rules.compatibility.CompatibilityLevel;
import io.apicurio.registry.rules.validity.ValidityLevel;
import io.apicurio.registry.utils.tests.DeletionEnabledProfile;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

@QuarkusTest
@TestProfile(DeletionEnabledProfile.class)
public class GroupRulesTest extends AbstractResourceTestBase {

    @Test
    public void testGroupRules() throws Exception {
        String groupId = TestUtils.generateGroupId();

        // Create a group
        CreateGroup createGroup = new CreateGroup();
        createGroup.setGroupId(groupId);
        clientV3.groups().post(createGroup);

        // Add a rule
        CreateRule createRule = new CreateRule();
        createRule.setRuleType(RuleType.VALIDITY);
        createRule.setConfig(ValidityLevel.FULL.name());
        clientV3.groups().byGroupId(groupId).rules().post(createRule);

        // Verify the rule was added
        Rule rule = clientV3.groups().byGroupId(groupId).rules().byRuleType(RuleType.VALIDITY.name()).get();
        Assertions.assertEquals(ValidityLevel.FULL.name(), rule.getConfig());

        // Try to add the rule again - should get a 409
        ProblemDetails error = Assertions.assertThrows(ProblemDetails.class, () -> {
            CreateRule cr = new CreateRule();
            cr.setRuleType(RuleType.VALIDITY);
            cr.setConfig(ValidityLevel.FULL.name());
            clientV3.groups().byGroupId(groupId).rules().post(cr);
        });
        Assertions.assertEquals("A rule named 'VALIDITY' already exists.", error.getTitle());

        // Add another rule
        createRule = new CreateRule();
        createRule.setRuleType(RuleType.COMPATIBILITY);
        createRule.setConfig(CompatibilityLevel.BACKWARD.name());
        clientV3.groups().byGroupId(groupId).rules().post(createRule);

        // Verify the rule was added
        rule = clientV3.groups().byGroupId(groupId).rules().byRuleType(RuleType.COMPATIBILITY.name()).get();
        Assertions.assertEquals(CompatibilityLevel.BACKWARD.name(), rule.getConfig());

        // Get the list of rules (should be 2 of them)
        List<RuleType> rules = clientV3.groups().byGroupId(groupId).rules().get();
        rules.sort((r1, r2) -> r1.name().compareToIgnoreCase(r2.name()));
        Assertions.assertEquals(2, rules.size());
        Assertions.assertEquals(List.of(RuleType.COMPATIBILITY, RuleType.VALIDITY), rules);

        // Update a rule's config
        Rule updateRule = new Rule();
        updateRule.setRuleType(RuleType.COMPATIBILITY);
        updateRule.setConfig("FULL");
        rule = clientV3.groups().byGroupId(groupId).rules().byRuleType(RuleType.COMPATIBILITY.name())
                .put(updateRule);
        Assertions.assertEquals(CompatibilityLevel.FULL.name(), rule.getConfig());

        // Get a single (updated) rule by name
        rule = clientV3.groups().byGroupId(groupId).rules().byRuleType(RuleType.COMPATIBILITY.name()).get();
        Assertions.assertEquals(CompatibilityLevel.FULL.name(), rule.getConfig());

        // Delete a rule
        clientV3.groups().byGroupId(groupId).rules().byRuleType(RuleType.COMPATIBILITY.name()).delete();

        // Get a single (deleted) rule by name (should fail with a 404)
        error = Assertions.assertThrows(ProblemDetails.class, () -> {
            clientV3.groups().byGroupId(groupId).rules().byRuleType(RuleType.COMPATIBILITY.name()).get();
        });
        Assertions.assertEquals("No rule named 'COMPATIBILITY' was found.", error.getTitle());

        // Get the list of rules (should be 1 of them)
        rules = clientV3.groups().byGroupId(groupId).rules().get();
        Assertions.assertEquals(1, rules.size());
        Assertions.assertEquals(List.of(RuleType.VALIDITY), rules);

        // Delete all rules
        clientV3.groups().byGroupId(groupId).rules().delete();

        // Get the list of rules (no rules now)
        rules = clientV3.groups().byGroupId(groupId).rules().get();
        Assertions.assertEquals(0, rules.size());

        // Add a rule to a group that doesn't exist.
        createRule = new CreateRule();
        createRule.setRuleType(RuleType.VALIDITY);
        createRule.setConfig("FULL");
        error = Assertions.assertThrows(ProblemDetails.class, () -> {
            CreateRule cr = new CreateRule();
            cr.setRuleType(RuleType.VALIDITY);
            cr.setConfig(ValidityLevel.FULL.name());
            clientV3.groups().byGroupId("group-that-does-not-exist").rules().post(cr);
        });
        Assertions.assertEquals("No group 'group-that-does-not-exist' was found.", error.getTitle());
    }

    @Test
    public void testDefaultGroupRulesLifecycle() throws Exception {
        // Before configuration: list is empty, single rule returns RuleNotFoundException, delete is a no-op
        List<RuleType> initialRules = clientV3.groups().byGroupId("default").rules().get();
        Assertions.assertEquals(0, initialRules.size());

        ProblemDetails notFound = Assertions.assertThrows(ProblemDetails.class, () -> {
            clientV3.groups().byGroupId("default").rules().byRuleType(RuleType.VALIDITY.name()).get();
        });
        Assertions.assertEquals("No rule named 'VALIDITY' was found.", notFound.getTitle());

        clientV3.groups().byGroupId("default").rules().delete();

        try {
            // Creating a rule directly on default lazily creates the group row
            CreateRule createRule = new CreateRule();
            createRule.setRuleType(RuleType.VALIDITY);
            createRule.setConfig(ValidityLevel.FULL.name());
            clientV3.groups().byGroupId("default").rules().post(createRule);

            GroupMetaData defaultMeta = clientV3.groups().byGroupId("default").get();
            Assertions.assertEquals("default", defaultMeta.getGroupId());

            Rule rule = clientV3.groups().byGroupId("default").rules().byRuleType(RuleType.VALIDITY.name()).get();
            Assertions.assertEquals(ValidityLevel.FULL.name(), rule.getConfig());

            // Duplicate rule returns 409
            ProblemDetails conflict = Assertions.assertThrows(ProblemDetails.class, () -> {
                CreateRule dup = new CreateRule();
                dup.setRuleType(RuleType.VALIDITY);
                dup.setConfig(ValidityLevel.FULL.name());
                clientV3.groups().byGroupId("default").rules().post(dup);
            });
            Assertions.assertEquals("A rule named 'VALIDITY' already exists.", conflict.getTitle());

            // Update rule
            Rule updateRule = new Rule();
            updateRule.setRuleType(RuleType.VALIDITY);
            updateRule.setConfig(ValidityLevel.SYNTAX_ONLY.name());
            Rule updated = clientV3.groups().byGroupId("default").rules()
                    .byRuleType(RuleType.VALIDITY.name()).put(updateRule);
            Assertions.assertEquals(ValidityLevel.SYNTAX_ONLY.name(), updated.getConfig());

            List<RuleType> rules = clientV3.groups().byGroupId("default").rules().get();
            Assertions.assertEquals(List.of(RuleType.VALIDITY), rules);

            // Delete single rule
            clientV3.groups().byGroupId("default").rules().byRuleType(RuleType.VALIDITY.name()).delete();

            ProblemDetails afterDelete = Assertions.assertThrows(ProblemDetails.class, () -> {
                clientV3.groups().byGroupId("default").rules().byRuleType(RuleType.VALIDITY.name()).get();
            });
            Assertions.assertEquals("No rule named 'VALIDITY' was found.", afterDelete.getTitle());
        } finally {
            clientV3.groups().byGroupId("default").rules().delete();
        }
    }

}
