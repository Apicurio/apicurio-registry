package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ArtifactMetaDataDto;
import io.apicurio.registry.storage.dto.ArtifactVersionMetaDataDto;
import io.apicurio.registry.storage.dto.ContentWrapperDto;
import io.apicurio.registry.storage.dto.GroupMetaDataDto;
import io.apicurio.registry.storage.error.GroupAlreadyExistsException;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Transaction behaviour of SQL storage writes (#11412): savepoints and single-transaction creates.
 * Concurrent creates are covered by {@link SqlConcurrentCreateTest}. Runs on H2 here and on the other
 * databases through the dialect subclasses.
 */
@QuarkusTest
public class SqlWriteTransactionTest {

    @Inject
    @Current
    protected RegistryStorage storage;

    @Inject
    protected HandleFactory handles;

    protected static String uniqueId(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    protected static ContentWrapperDto avro(String recordName) {
        String schema = "{\"type\":\"record\",\"name\":\"" + recordName.replaceAll("[^A-Za-z0-9]", "")
                + "\",\"fields\":[{\"name\":\"f\",\"type\":\"string\"}]}";
        return ContentWrapperDto.builder().contentType(ContentTypes.APPLICATION_JSON)
                .content(ContentHandle.create(schema)).references(Collections.emptyList()).build();
    }

    protected Pair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> create(String groupId, String artifactId,
            ContentWrapperDto content, boolean dryRun) {
        return storage.createArtifact(groupId, artifactId, ArtifactType.AVRO, null, null, content, null,
                Collections.emptyList(), false, dryRun, "owner");
    }

    protected long countRows(String sql, String param) {
        return handles.withHandleNoException(handle -> {
            return handle.createQuery(sql).bind(0, param).mapTo(Long.class).one();
        });
    }

    protected static GroupMetaDataDto group(String groupId) {
        long now = System.currentTimeMillis();
        return GroupMetaDataDto.builder().groupId(groupId).owner("owner").createdOn(now).modifiedOn(now)
                .build();
    }

    @Test
    void handledFailureUnderSavepointDoesNotRollBackTheTransaction() {
        String existing = uniqueId("sp-existing");
        String created = uniqueId("sp-created");
        storage.createGroup(group(existing));

        handles.withHandleNoException(handle -> {
            GroupAlreadyExistsException failure = assertThrows(GroupAlreadyExistsException.class,
                    () -> handle.inSavepoint(h -> {
                        storage.createGroup(group(existing));
                        return null;
                    }));
            assertEquals(existing, failure.getGroupId());
            // The transaction is still usable and still commits.
            storage.createGroup(group(created));
            return null;
        });

        assertTrue(storage.isGroupExists(created));
    }

    @Test
    void savepointRollsBackOnlyTheWorkInsideIt() {
        String kept = uniqueId("sp-kept");
        String undone = uniqueId("sp-undone");

        handles.withHandleNoException(handle -> {
            storage.createGroup(group(kept));
            assertThrows(IllegalStateException.class, () -> handle.inSavepoint(h -> {
                storage.createGroup(group(undone));
                throw new IllegalStateException("fail after the insert");
            }));
            return null;
        });

        assertTrue(storage.isGroupExists(kept));
        assertFalse(storage.isGroupExists(undone));
    }

    @Test
    void dryRunCreateLeavesNoGroupContentOrArtifact() {
        String groupId = uniqueId("dry-run");
        String artifactId = uniqueId("a");
        ContentWrapperDto content = avro(artifactId);
        long contentRowsBefore = countRows("SELECT COUNT(*) FROM content WHERE contentType = ?",
                ContentTypes.APPLICATION_JSON);

        Pair<ArtifactMetaDataDto, ArtifactVersionMetaDataDto> result = create(groupId, artifactId, content,
                true);

        assertEquals(artifactId, result.getLeft().getArtifactId());
        assertEquals("1", result.getRight().getVersion());
        assertFalse(storage.isGroupExists(groupId));
        assertFalse(storage.isArtifactExists(groupId, artifactId));
        assertEquals(contentRowsBefore, countRows("SELECT COUNT(*) FROM content WHERE contentType = ?",
                ContentTypes.APPLICATION_JSON));
    }

    @Test
    void createInNewGroupCreatesGroupAndArtifact() {
        // Automatic group creation is enabled by default, so the group is created with the artifact.
        String groupId = uniqueId("auto-group");
        String artifactId = uniqueId("a");

        create(groupId, artifactId, avro(artifactId), false);

        assertTrue(storage.isGroupExists(groupId));
        assertEquals(1L, storage.countArtifactVersions(groupId, artifactId));
    }
}
