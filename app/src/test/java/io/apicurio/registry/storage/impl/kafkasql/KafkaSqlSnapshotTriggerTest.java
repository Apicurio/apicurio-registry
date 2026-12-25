package io.apicurio.registry.storage.impl.kafkasql;

import io.apicurio.registry.storage.impl.util.ProducerActions;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What {@link KafkaSqlRegistryStorage#triggerSnapshotCreation()} publishes when the consumer thread did not
 * record where the snapshot's marker is in the journal.
 */
class KafkaSqlSnapshotTriggerTest {

    @SuppressWarnings("unchecked")
    @Test
    void testWarnsWhenTheSnapshotIsPublishedWithoutAMarkerPosition() {
        KafkaSqlConfiguration configuration = mock(KafkaSqlConfiguration.class);
        when(configuration.getSnapshotStoreLocation()).thenReturn("/store");
        when(configuration.getSnapshotsTopic()).thenReturn("kafkasql-snapshots");
        KafkaSqlSubmitter submitter = mock(KafkaSqlSubmitter.class);
        when(submitter.submitMessage(any())).thenReturn(CompletableFuture.completedFuture(UUID.randomUUID()));
        // Nothing fills in the marker slot: no consumer thread runs here.
        KafkaSqlCoordinator coordinator = mock(KafkaSqlCoordinator.class);
        when(coordinator.waitForResponse(any())).thenReturn("/store/snapshot.sql.gz");
        ProducerActions<String, String> snapshotsProducer = mock(ProducerActions.class);
        when(snapshotsProducer.apply(any()))
                .thenReturn(CompletableFuture.completedFuture(mock(RecordMetadata.class)));
        Logger log = mock(Logger.class);

        KafkaSqlRegistryStorage storage = new KafkaSqlRegistryStorage();
        storage.configuration = configuration;
        storage.submitter = submitter;
        storage.coordinator = coordinator;
        storage.snapshotsProducer = snapshotsProducer;
        storage.log = log;

        Assertions.assertEquals("/store/snapshot.sql.gz", storage.triggerSnapshotCreation());

        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(snapshotsProducer).apply(captor.capture());
        ProducerRecord<String, String> published = captor.getValue();
        Assertions.assertEquals(0, published.headers().toArray().length);
        verify(log).warn(eq("The journal position of the marker of snapshot {} is unknown, so a restore from "
                + "this snapshot will read the journal from the beginning."), eq(published.key()));
    }
}
