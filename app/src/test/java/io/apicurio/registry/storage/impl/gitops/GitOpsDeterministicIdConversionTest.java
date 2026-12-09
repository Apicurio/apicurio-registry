package io.apicurio.registry.storage.impl.gitops;

import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.util.GitopsTestProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Duration;
import java.util.Set;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises the real GitOps load path end to end for {@code contentId} generation, rather than
 * calling {@code DeterministicIdGenerator} directly on hand-built bytes, as
 * {@code DeterministicIdGeneratorTest} does. A unit test that calls the generator in isolation
 * can't catch a regression in the *wiring* around it -- for example, a change to which files get
 * run through {@code ContentTypeUtil.yamlToJson()} before hashing, or to {@code detectContentType()}'s
 * extension handling, both of which decide what bytes {@code contentId} actually sees. See
 * "Deterministic ID stability" in docs/dev/compatibility.md.
 * <p>
 * The fixture ({@code git/deterministic-id-conversion}) deliberately covers both sides of the
 * YAML-to-JSON conversion boundary described there:
 * <ul>
 *   <li>{@code widget-source.txt}: genuine YAML syntax, not JSON- or XML-shaped, with an
 *       unrecognized extension -- the uncommon case that actually gets converted before hashing.</li>
 *   <li>{@code gadget-source.avsc}: a JSON-object-shaped Avro schema, starting with a literal
 *       brace -- the common case, which {@code ContentTypeUtil.isParsableYaml()} rejects and
 *       leaves unconverted, hashed as committed.</li>
 * </ul>
 * Both expected IDs are pinned (computed once from the real conversion output, not derived
 * algebraically from it), so a change to {@code yamlToJson()}'s formatting, to
 * {@code isParsableYaml()}'s guard, or to the deterministic ID generator itself would fail this
 * test, the same way it would silently change IDs for a real deployment's content.
 */
@QuarkusTest
@TestProfile(GitopsTestProfile.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GitOpsDeterministicIdConversionTest {

    @Inject
    @Current
    RegistryStorage storage;

    @BeforeAll
    void loadTestData() {
        final var testRepository = GitTestRepositoryManager.getTestRepository();
        testRepository.load("git/deterministic-id-conversion");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertEquals(Set.of("widget", "gadget"), storage.getArtifactIds(10));
        });
    }

    @Test
    void yamlStyleContentIsConvertedBeforeHashing() {
        var version = storage.getArtifactVersionMetaData("default", "widget", "1");
        // Pinned: DeterministicIdGenerator.contentId() of yamlToJson()'s actual output for
        // widget-source.txt's content, computed once and hardcoded -- not recomputed here, so a
        // change to the conversion's formatting shows up as a test failure, not a passing test
        // that silently agrees with itself.
        assertEquals(7195453880826278190L, version.getContentId());
        // Pinned: DeterministicIdGenerator.globalId("default", "widget", "1") -- globalId goes
        // through a separate wiring path (importVersion()) than contentId, so this catches a
        // regression there too, e.g. swapped groupId/artifactId/version arguments.
        assertEquals(8767496395779042892L, version.getGlobalId());
    }

    @Test
    void jsonStyleContentIsHashedAsCommittedNotConverted() {
        var version = storage.getArtifactVersionMetaData("default", "gadget", "1");
        // Pinned: DeterministicIdGenerator.contentId() of gadget-source.avsc's bytes exactly as
        // committed (no yamlToJson() conversion -- it starts with '{', so isParsableYaml()
        // rejects it).
        assertEquals(6610257046594900777L, version.getContentId());
        // Pinned: DeterministicIdGenerator.globalId("default", "gadget", "1").
        assertEquals(5142065455057617844L, version.getGlobalId());
    }
}
