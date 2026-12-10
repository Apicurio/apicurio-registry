package io.apicurio.registry.config;

import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DeprecatedPropertiesCheck}.
 */
public class DeprecatedPropertiesCheckTest {

    private Config config;
    private Logger log;
    private DeprecatedPropertiesCheck check;

    @BeforeEach
    void setUp() {
        config = mock(Config.class);
        log = mock(Logger.class);

        check = new DeprecatedPropertiesCheck(List.of(
                new DeprecatedPropertiesCheck.DeprecatedPropertyDef(
                        "apicurio.example.old", "apicurio.example.new", "3.3.0", "4.0.0", false),
                new DeprecatedPropertiesCheck.DeprecatedPropertyDef(
                        "apicurio.removed.old", "apicurio.removed.new", "2.5.0", "3.0.0", true),
                new DeprecatedPropertiesCheck.DeprecatedPropertyDef(
                        "apicurio.legacy.withoutreplacement", null, "2.0.0", "3.0.0", true)
        ));
        check.config = config;
        check.log = log;
    }

    @Test
    void testNoPropertiesSetPassesValidation() {
        when(config.getOptionalValue("apicurio.example.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.example.new", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.removed.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.removed.new", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.legacy.withoutreplacement", String.class)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> check.validate());
    }

    @Test
    void testPhase1DeprecatedPropertySetLogsWarning() {
        when(config.getOptionalValue("apicurio.example.old", String.class)).thenReturn(Optional.of("oldValue"));
        when(config.getOptionalValue("apicurio.example.new", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.removed.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.legacy.withoutreplacement", String.class)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> check.validate());

        verify(log).warn("Property '{}' is deprecated since {} and will be removed in {}. Use '{}' instead.",
                "apicurio.example.old", "3.3.0", "4.0.0", "apicurio.example.new");
    }

    @Test
    void testPhase1BothPropertiesSetLogsPrecedenceWarning() {
        when(config.getOptionalValue("apicurio.example.old", String.class)).thenReturn(Optional.of("oldValue"));
        when(config.getOptionalValue("apicurio.example.new", String.class)).thenReturn(Optional.of("newValue"));
        when(config.getOptionalValue("apicurio.removed.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.legacy.withoutreplacement", String.class)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> check.validate());

        verify(log).warn("Both '{}' (deprecated since {}) and '{}' are configured. '{}' will take precedence.",
                "apicurio.example.old", "3.3.0", "apicurio.example.new", "apicurio.example.new");
    }

    @Test
    void testPhase2RemovedPropertySetThrowsException() {
        when(config.getOptionalValue("apicurio.example.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.removed.old", String.class)).thenReturn(Optional.of("removedValue"));
        when(config.getOptionalValue("apicurio.removed.new", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.legacy.withoutreplacement", String.class)).thenReturn(Optional.empty());

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> check.validate());

        assertTrue(ex.getMessage().contains("apicurio.removed.old"));
        assertTrue(ex.getMessage().contains("was removed in 3.0.0"));
        verify(log).error("Property '{}' was removed in {}. Use '{}' instead.",
                "apicurio.removed.old", "3.0.0", "apicurio.removed.new");
    }

    @Test
    void testPhase2RemovedPropertyBothSetThrowsException() {
        when(config.getOptionalValue("apicurio.example.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.removed.old", String.class)).thenReturn(Optional.of("removedValue"));
        when(config.getOptionalValue("apicurio.removed.new", String.class)).thenReturn(Optional.of("newValue"));
        when(config.getOptionalValue("apicurio.legacy.withoutreplacement", String.class)).thenReturn(Optional.empty());

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> check.validate());

        assertTrue(ex.getMessage().contains("apicurio.removed.old"));
        verify(log).error("Property '{}' was removed in {}. Use '{}' instead.",
                "apicurio.removed.old", "3.0.0", "apicurio.removed.new");
    }

    @Test
    void testPhase2RemovedPropertyNullReplacementNameMessage() {
        when(config.getOptionalValue("apicurio.example.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.removed.old", String.class)).thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.legacy.withoutreplacement", String.class)).thenReturn(Optional.of("val"));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> check.validate());

        assertTrue(ex.getMessage().contains("Property 'apicurio.legacy.withoutreplacement' was removed in 3.0.0."));
        verify(log).error("Property '{}' was removed in {}.", "apicurio.legacy.withoutreplacement", "3.0.0");
    }

    @Test
    void testBlankPropertyValueIsIgnored() {
        when(config.getOptionalValue("apicurio.example.old", String.class)).thenReturn(Optional.of("  "));
        when(config.getOptionalValue("apicurio.example.new", String.class)).thenReturn(Optional.of(""));
        when(config.getOptionalValue("apicurio.removed.old", String.class)).thenReturn(Optional.of("   "));

        assertDoesNotThrow(() -> check.validate());
    }

    @Test
    void testDefaultConstructorRegistersKnownProperties() {
        DeprecatedPropertiesCheck defaultCheck = new DeprecatedPropertiesCheck();
        List<String> oldNames = defaultCheck.getRegistry().stream()
                .map(DeprecatedPropertiesCheck.DeprecatedPropertyDef::getOldName).toList();
        assertEquals(List.of(
                "apicurio.rest.compression.enabled",
                "apicurio.compat.json-schema.use-apitomy",
                "apicurio.usage.dead-threshold-days",
                "apicurio.a2a.agent.protocol-version",
                "apicurio.ai-catalog.spec-version",
                "apicurio.ard.federation.default",
                "apicurio.a2a.agent.name",
                "apicurio.ai-catalog.host-name",
                "apicurio.kafkasql.ssl.truststore.password",
                "apicurio.kafkasql.ssl.keystore.location",
                "apicurio.kafkasql.ssl.keystore.type",
                "apicurio.kafkasql.ssl.keystore.password",
                "apicurio.kafkasql.ssl.key.password",
                "apicurio.gitops.id",
                "apicurio.kubernetesops.id",
                "apicurio.gitops.repo.origin.branch",
                "apicurio.gitops.refresh.every",
                "apicurio.kubernetesops.refresh.every",
                "apicurio.gitops.repo.origin.uri",
                "apicurio.gitops.workdir"), oldNames);
        List<String> replacementNames = defaultCheck.getRegistry().stream()
                .map(DeprecatedPropertiesCheck.DeprecatedPropertyDef::getReplacementName).toList();
        // The REST compression switch, JSON Schema checker, dead-threshold and advertised-version
        // properties have no replacement: they do nothing.
        assertEquals(Arrays.asList(
                null,
                null,
                null,
                null,
                null,
                null,
                "apicurio.instance.name",
                "apicurio.instance.name",
                "apicurio.kafkasql.security.ssl.truststore.password",
                "apicurio.kafkasql.security.ssl.keystore.location",
                "apicurio.kafkasql.security.ssl.keystore.type",
                "apicurio.kafkasql.security.ssl.keystore.password",
                "apicurio.kafkasql.security.ssl.key.password",
                "apicurio.polling-storage.id",
                "apicurio.polling-storage.id",
                "apicurio.gitops.repo.branch",
                "apicurio.polling-storage.poll-period",
                "apicurio.polling-storage.poll-period",
                null,
                null), replacementNames);
    }

    /**
     * The GitOps and KubernetesOps properties that 3.2.1 removed are reported as removed, so a 3.2.0
     * configuration fails at startup with the replacement, instead of starting without its settings.
     */
    @Test
    void testGitOpsPropertiesRemovedIn321FailStartup() {
        DeprecatedPropertiesCheck defaultCheck = new DeprecatedPropertiesCheck();
        defaultCheck.config = config;
        defaultCheck.log = log;
        when(config.getOptionalValue(anyString(), eq(String.class)))
                .thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.gitops.id", String.class)).thenReturn(Optional.of("prod"));
        when(config.getOptionalValue("apicurio.kubernetesops.id", String.class)).thenReturn(Optional.of("prod"));
        when(config.getOptionalValue("apicurio.gitops.repo.origin.uri", String.class))
                .thenReturn(Optional.of("https://github.com/example/repo.git"));
        when(config.getOptionalValue("apicurio.gitops.refresh.every", String.class)).thenReturn(Optional.of("30s"));
        when(config.getOptionalValue("apicurio.kubernetesops.refresh.every", String.class)).thenReturn(Optional.of("30s"));
        when(config.getOptionalValue("apicurio.gitops.repo.origin.branch", String.class)).thenReturn(Optional.of("main"));
        when(config.getOptionalValue("apicurio.gitops.workdir", String.class)).thenReturn(Optional.of("/data"));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> defaultCheck.validate());

        assertTrue(ex.getMessage().contains(
                "Property 'apicurio.gitops.id' was removed in 3.2.1. Use 'apicurio.polling-storage.id' instead."),
                ex.getMessage());
        assertTrue(ex.getMessage().contains("Property 'apicurio.kubernetesops.id' was removed in 3.2.1."
                + " Use 'apicurio.polling-storage.id' instead."), ex.getMessage());
        assertTrue(ex.getMessage().contains("Property 'apicurio.gitops.repo.origin.uri' was removed in 3.2.1."
                + " The registry no longer clones the repository: run the GitOps sync container and set its"
                + " APICURIO_GITOPS_REPO_URL variable."), ex.getMessage());
        assertTrue(ex.getMessage().contains("Property 'apicurio.gitops.refresh.every' was removed in 3.2.1."
                + " Use 'apicurio.polling-storage.poll-period' instead."), ex.getMessage());
        assertTrue(ex.getMessage().contains("Property 'apicurio.kubernetesops.refresh.every' was removed in 3.2.1."
                + " Use 'apicurio.polling-storage.poll-period' instead."), ex.getMessage());
        assertTrue(ex.getMessage().contains("Property 'apicurio.gitops.repo.origin.branch' was removed in 3.2.1."
                + " Use 'apicurio.gitops.repo.branch' instead. Set the same branch in the GitOps sync container's"
                + " APICURIO_GITOPS_REPO_BRANCH variable."), ex.getMessage());
        assertTrue(ex.getMessage().contains("Property 'apicurio.gitops.workdir' was removed in 3.2.1."
                + " The registry reads repositories from apicurio.gitops.workspace, where the GitOps sync"
                + " container keeps them."), ex.getMessage());
        verify(log).error("Property '{}' was removed in {}. Use '{}' instead.",
                "apicurio.gitops.refresh.every", "3.2.1", "apicurio.polling-storage.poll-period");
    }

    @Test
    void testCurrentGitOpsPropertiesPass() {
        DeprecatedPropertiesCheck defaultCheck = new DeprecatedPropertiesCheck();
        defaultCheck.config = config;
        defaultCheck.log = log;
        when(config.getOptionalValue(anyString(), eq(String.class)))
                .thenReturn(Optional.empty());
        when(config.getOptionalValue("apicurio.polling-storage.id", String.class)).thenReturn(Optional.of("prod"));
        when(config.getOptionalValue("apicurio.gitops.repo.branch", String.class)).thenReturn(Optional.of("main"));

        assertDoesNotThrow(() -> defaultCheck.validate());
    }

    /**
     * A property can be deprecated without a replacement, because it no longer does anything. The
     * warning then says so through the note, rather than pointing at a replacement that doesn't exist.
     */
    @Test
    void testDeprecatedPropertyWithoutReplacementLogsNote() {
        var withoutReplacement = new DeprecatedPropertiesCheck(List.of(new DeprecatedPropertiesCheck.DeprecatedPropertyDef(
                "apicurio.example.inert", null, "3.4.0", "4.0.0", false, "It no longer has any effect.")));
        withoutReplacement.config = config;
        withoutReplacement.log = log;
        when(config.getOptionalValue("apicurio.example.inert", String.class)).thenReturn(Optional.of("false"));

        assertDoesNotThrow(() -> withoutReplacement.validate());

        verify(log).warn("Property '{}' is deprecated since {} and will be removed in {}.{}",
                "apicurio.example.inert", "3.4.0", "4.0.0", " It no longer has any effect.");
    }

    @Test
    void testDeadThresholdDaysDeprecationWarnsThatItHasNoEffect() {
        DeprecatedPropertiesCheck defaultCheck = new DeprecatedPropertiesCheck();
        defaultCheck.config = config;
        defaultCheck.log = log;
        when(config.getOptionalValue("apicurio.usage.dead-threshold-days", String.class)).thenReturn(Optional.of("14"));

        assertDoesNotThrow(() -> defaultCheck.validate());

        verify(log).warn("Property '{}' is deprecated since {} and will be removed in {}.{}",
                "apicurio.usage.dead-threshold-days", "3.4.0", "4.0.0",
                " It has no effect: a schema version whose last fetch is older than the stale threshold"
                        + " (apicurio.usage.stale-threshold-days) is classified as DEAD.");
    }

    /**
     * The runtime compression switch could be set to false through the operator's env, so it is
     * deprecated rather than removed: startup goes on, and the warning says it does nothing.
     */
    @Test
    void testRestCompressionEnabledDeprecationWarnsThatItHasNoEffect() {
        DeprecatedPropertiesCheck defaultCheck = new DeprecatedPropertiesCheck();
        defaultCheck.config = config;
        defaultCheck.log = log;
        when(config.getOptionalValue("apicurio.rest.compression.enabled", String.class)).thenReturn(Optional.of("false"));

        assertDoesNotThrow(() -> defaultCheck.validate());

        verify(log).warn("Property '{}' is deprecated since {} and will be removed in {}.{}",
                "apicurio.rest.compression.enabled", "3.5.0", "4.0.0",
                " It has no effect: the Quarkus HTTP layer compresses REST API responses, as set at build time by"
                        + " quarkus.http.enable-compression.");
    }
}
