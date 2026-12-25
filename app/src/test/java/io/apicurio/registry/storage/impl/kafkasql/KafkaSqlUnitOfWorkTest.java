package io.apicurio.registry.storage.impl.kafkasql;

import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.GroupMetaDataDto;
import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.apicurio.registry.utils.tests.KafkasqlTestProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the documented KafkaSQL behaviour of {@link RegistryStorage#inUnitOfWork}: the work runs as is, and
 * its writes are not atomic. Each write is its own journal message, so a failure part way through leaves
 * the earlier writes in place.
 */
@QuarkusTest
@TestProfile(KafkasqlTestProfile.class)
@Tag(ApicurioTestTags.SLOW)
public class KafkaSqlUnitOfWorkTest {

    @Inject
    @Current
    RegistryStorage storage;

    private static GroupMetaDataDto group(String groupId) {
        long now = System.currentTimeMillis();
        return GroupMetaDataDto.builder().groupId(groupId).owner("owner").createdOn(now).modifiedOn(now)
                .build();
    }

    @Test
    void writesBeforeAFailureInsideAUnitOfWorkAreKept() {
        String groupId = "kafkasql-uow-" + UUID.randomUUID();

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> storage.inUnitOfWork(() -> {
                    storage.createGroup(group(groupId));
                    throw new IllegalStateException("abort the unit");
                }));

        assertEquals("abort the unit", failure.getMessage());
        assertTrue(storage.isGroupExists(groupId));
    }
}
