package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ArtifactMetaDataDto;
import io.apicurio.registry.storage.dto.ArtifactVersionMetaDataDto;
import io.apicurio.registry.storage.dto.ContentWrapperDto;
import io.apicurio.registry.storage.error.ArtifactAlreadyExistsException;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ManagedContext;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for concurrent artifact creation in a brand-new group with identical content (#11547).
 * Runs on H2 here and on MySQL / PostgreSQL / SQL Server through dialect subclasses.
 */
@QuarkusTest
public class SqlConcurrentCreateTest {

    protected static final int THREADS = 8;

    @Inject
    @Current
    protected RegistryStorage storage;

    protected static String uniqueId(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    protected static ContentWrapperDto avro(String recordName) {
        String schema = "{\"type\":\"record\",\"name\":\"" + recordName.replaceAll("[^A-Za-z0-9]", "")
                + "\",\"fields\":[{\"name\":\"f\",\"type\":\"string\"}]}";
        return ContentWrapperDto.builder().contentType(ContentTypes.APPLICATION_JSON)
                .content(ContentHandle.create(schema)).references(Collections.emptyList()).build();
    }

    protected static ContentWrapperDto agentCard(String skillId) {
        String card = """
                {"name":"Agent","description":"Agent","version":"1","capabilities":{"streaming":true},
                 "skills":[{"id":"%s","name":"Skill","description":"Skill","tags":["test"]}],
                 "defaultInputModes":["text"],"defaultOutputModes":["text"]}
                """.formatted(skillId);
        return ContentWrapperDto.builder().contentType(ContentTypes.APPLICATION_JSON)
                .content(ContentHandle.create(card)).references(Collections.emptyList()).build();
    }

    protected Pair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> create(String groupId, String artifactId,
            String artifactType, ContentWrapperDto content) {
        return storage.createArtifact(groupId, artifactId, artifactType, null, null, content, null,
                Collections.emptyList(), false, false, "owner");
    }

    @Test
    void concurrentCreatesInNewGroupWithSameContentAllSucceed() throws Exception {
        String groupId = uniqueId("concurrent-group");
        ContentWrapperDto content = avro(groupId);
        byte[] expectedBytes = content.getContent().bytes();

        List<Throwable> outcomes = runConcurrently(THREADS, i -> {
            create(groupId, "a" + i, ArtifactType.AVRO, content);
            return null;
        });

        assertEquals(Collections.nCopies(THREADS, null), outcomes, "outcomes: " + outcomes);
        assertTrue(storage.isGroupExists(groupId));

        List<Long> contentIds = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            String artifactId = "a" + i;
            assertTrue(storage.isArtifactExists(groupId, artifactId), "missing artifact " + artifactId);
            assertEquals(1L, storage.countArtifactVersions(groupId, artifactId));
            assertEquals("1", storage.getBranchTip(new GA(groupId, artifactId), BranchId.LATEST,
                    Collections.emptySet()).getRawVersionId());
            contentIds.add(storage.getArtifactVersionMetaData(groupId, artifactId, "1").getContentId());
        }

        assertEquals(1L, contentIds.stream().distinct().count(), "expected deduplicated contentIds: " + contentIds);
        long sharedContentId = contentIds.get(0);
        assertArrayEquals(expectedBytes, storage.getContentById(sharedContentId).getContent().bytes());
    }

    @Test
    void concurrentCreatesOfSameArtifactInNewGroupHaveSingleWinner() throws Exception {
        String groupId = uniqueId("concurrent-same");
        String artifactId = uniqueId("a");
        ContentWrapperDto content = avro(artifactId);

        List<Throwable> outcomes = runConcurrently(THREADS, i -> {
            create(groupId, artifactId, ArtifactType.AVRO, content);
            return null;
        });

        long winners = outcomes.stream().filter(o -> o == null).count();
        long conflicts = outcomes.stream().filter(o -> o instanceof ArtifactAlreadyExistsException).count();
        assertEquals(1L, winners, "outcomes: " + outcomes);
        assertEquals(THREADS - 1L, conflicts, "outcomes: " + outcomes);
        assertTrue(storage.isGroupExists(groupId));
        assertEquals(1L, storage.countArtifactVersions(groupId, artifactId));
    }

    @Test
    void concurrentCreatesInNewGroupWithStructuredContentAllSucceed() throws Exception {
        String groupId = uniqueId("concurrent-structured");
        String skill = "skill" + UUID.randomUUID().toString().replace("-", "");
        ContentWrapperDto content = agentCard(skill);
        byte[] expectedBytes = content.getContent().bytes();

        List<Throwable> outcomes = runConcurrently(THREADS, i -> {
            create(groupId, "agent" + i, "AGENT_CARD", content);
            return null;
        });

        assertEquals(Collections.nCopies(THREADS, null), outcomes, "outcomes: " + outcomes);
        assertTrue(storage.isGroupExists(groupId));

        List<Long> contentIds = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            String artifactId = "agent" + i;
            assertTrue(storage.isArtifactExists(groupId, artifactId), "missing artifact " + artifactId);
            assertEquals(1L, storage.countArtifactVersions(groupId, artifactId));
            contentIds.add(storage.getArtifactVersionMetaData(groupId, artifactId, "1").getContentId());
        }

        assertEquals(1L, contentIds.stream().distinct().count(), "expected deduplicated contentIds: " + contentIds);
        assertArrayEquals(expectedBytes, storage.getContentById(contentIds.get(0)).getContent().bytes());
    }

    @Test
    void concurrentDryRunsAndCreatesWithSameContentAllSucceed() throws Exception {
        // A dry run holds the lock of the content row it inserted until it rolls back. The other creates
        // of the same content wait for it, and on MySQL the waiters can deadlock when the row is rolled
        // back; the bounded deadlock retry must absorb that.
        String groupId = uniqueId("concurrent-dry-run");
        ContentWrapperDto content = avro(groupId);

        List<Throwable> outcomes = runConcurrently(THREADS, i -> {
            storage.createArtifact(groupId, "a" + i, ArtifactType.AVRO, null, null, content, null,
                    Collections.emptyList(), false, i % 2 == 0, "owner");
            return null;
        });

        assertEquals(Collections.nCopies(THREADS, null), outcomes, "outcomes: " + outcomes);
        for (int i = 0; i < THREADS; i++) {
            String artifactId = "a" + i;
            assertEquals(i % 2 != 0, storage.isArtifactExists(groupId, artifactId), artifactId);
        }
    }

    @FunctionalInterface
    protected interface IndexedTask {
        Void run(int index) throws Exception;
    }

    protected static List<Throwable> runConcurrently(int threads, IndexedTask task) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CyclicBarrier barrier = new CyclicBarrier(threads);
            List<Future<Void>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                Callable<Void> callable = () -> {
                    ManagedContext requestContext = Arc.container().requestContext();
                    requestContext.activate();
                    try {
                        barrier.await(30, TimeUnit.SECONDS);
                        return task.run(index);
                    } finally {
                        requestContext.terminate();
                    }
                };
                futures.add(executor.submit(callable));
            }

            List<Throwable> outcomes = new ArrayList<>();
            for (Future<Void> future : futures) {
                try {
                    future.get(60, TimeUnit.SECONDS);
                    outcomes.add(null);
                } catch (ExecutionException e) {
                    outcomes.add(e.getCause());
                }
            }
            return outcomes;
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }
}
