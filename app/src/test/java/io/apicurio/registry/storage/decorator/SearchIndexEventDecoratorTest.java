package io.apicurio.registry.storage.decorator;

import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.ArtifactMetaDataDto;
import io.apicurio.registry.storage.dto.ArtifactVersionMetaDataDto;
import io.apicurio.registry.storage.impl.search.VersionCreatedEvent;
import io.apicurio.registry.storage.impl.sql.AbstractHandleFactory;
import io.apicurio.registry.storage.impl.sql.MockHandleFactories;
import jakarta.enterprise.event.Event;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Search index events are fired once the write commits, and never for a write that is rolled back.
 */
class SearchIndexEventDecoratorTest {

    private static final VersionCreatedEvent EXPECTED_EVENT = new VersionCreatedEvent("g", "a", "1", 7L, 3L);

    private AbstractHandleFactory handles;
    private Event<VersionCreatedEvent> versionCreatedEvent;
    private SearchIndexEventDecorator decorator;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        RegistryStorage delegate = mock(RegistryStorage.class);
        ArtifactVersionMetaDataDto version = ArtifactVersionMetaDataDto.builder().groupId("g")
                .artifactId("a").version("1").globalId(7L).contentId(3L).build();
        when(delegate.createArtifact("g", "a", "AVRO", null, null, null, null, Collections.emptyList(),
                false, false, "owner")).thenReturn(Pair.of(new ArtifactMetaDataDto(), version));

        handles = MockHandleFactories.create();
        versionCreatedEvent = mock(Event.class);
        decorator = new SearchIndexEventDecorator();
        decorator.handles = handles;
        decorator.versionCreatedEvent = versionCreatedEvent;
        decorator.setDelegate(delegate);
    }

    private void create() {
        decorator.createArtifact("g", "a", "AVRO", null, null, null, null, Collections.emptyList(), false,
                false, "owner");
    }

    @Test
    void eventIsFiredRightAwayOutsideATransaction() {
        create();

        verify(versionCreatedEvent).fire(EXPECTED_EVENT);
    }

    @Test
    void eventIsFiredOnlyOnceTheUnitOfWorkCommits() {
        handles.inUnitOfWork(() -> {
            create();
            verify(versionCreatedEvent, never()).fire(any());
            return null;
        });

        verify(versionCreatedEvent).fire(EXPECTED_EVENT);
    }

    @Test
    void noEventIsFiredWhenTheUnitOfWorkRollsBack() {
        assertThrows(IllegalStateException.class, () -> handles.inUnitOfWork(() -> {
            create();
            throw new IllegalStateException("abort the unit");
        }));

        verify(versionCreatedEvent, never()).fire(any());
    }
}
