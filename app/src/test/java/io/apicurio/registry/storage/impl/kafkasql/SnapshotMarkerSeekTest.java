package io.apicurio.registry.storage.impl.kafkasql;

import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.InterruptException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.WakeupException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Where {@link SnapshotMarkerSeek} starts the journal consumer once partitions are assigned.
 */
public class SnapshotMarkerSeekTest {

    private static final String TOPIC = "journal";
    private static final TopicPartition P0 = new TopicPartition(TOPIC, 0);
    private static final TopicPartition P1 = new TopicPartition(TOPIC, 1);

    /** Thrown by endOffsets once set; MockConsumer.setOffsetsException only fails beginningOffsets here. */
    private KafkaException endOffsetsFailure;
    /** KafkaConsumer rewinds every assigned partition for an empty collection; MockConsumer does not. */
    private int emptySeekToBeginningCalls;

    private final MockConsumer<String, String> consumer = new MockConsumer<>(OffsetResetStrategy.EARLIEST) {
        @Override
        public synchronized Map<TopicPartition, Long> endOffsets(Collection<TopicPartition> partitions) {
            if (endOffsetsFailure != null) {
                throw endOffsetsFailure;
            }
            return super.endOffsets(partitions);
        }

        @Override
        public synchronized void seekToBeginning(Collection<TopicPartition> partitions) {
            if (partitions.isEmpty()) {
                emptySeekToBeginningCalls++;
            }
            super.seekToBeginning(partitions);
        }
    };
    private final AtomicReference<JournalPosition> marker = new AtomicReference<>(new JournalPosition(1, 40));

    @Test
    void testSeeksToTheMarkerWhenOtherPartitionsAreEmpty() {
        assign(Map.of(P0, 0L, P1, 50L));

        listener(false).onPartitionsAssigned(List.of(P0, P1));

        Assertions.assertEquals(40, consumer.position(P1));
        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertEquals(new JournalPosition(1, 40), marker.get(), "The seek must still be checked");
    }

    @Test
    void testSeeksToTheMarkerOnASinglePartitionJournal() {
        marker.set(new JournalPosition(0, 40));
        assign(Map.of(P0, 50L));

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(40, consumer.position(P0));
    }

    @Test
    void testScansTheWholeJournalWhenAnotherPartitionHoldsRecords() {
        assign(Map.of(P0, 3L, P1, 50L));

        listener(false).onPartitionsAssigned(List.of(P0, P1));

        Assertions.assertEquals(0, consumer.position(P1));
        Assertions.assertNull(marker.get(), "Without a seek there is no position to check");
    }

    @Test
    void testDoesNotRewindOnceTheMarkerWasProcessed() {
        assign(Map.of(P0, 0L, P1, 50L));
        consumer.seek(P1, 45);

        listener(true).onPartitionsAssigned(List.of(P0, P1));

        Assertions.assertEquals(45, consumer.position(P1));
    }

    @Test
    void testScansWhenTheMarkerOffsetIsAtTheEndOfThePartition() {
        // A seek there would leave an idle journal with no record to check.
        marker.set(new JournalPosition(0, 50));
        assign(Map.of(P0, 50L));

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertNull(marker.get(), "Without a seek there is no position to check");
    }

    @Test
    void testScansWhenTheMarkerOffsetIsBelowTheStartOfThePartition() {
        marker.set(new JournalPosition(0, 5));
        assign(Map.of(P0, 50L));
        consumer.updateBeginningOffsets(Map.of(P0, 10L));

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(10, consumer.position(P0));
        Assertions.assertNull(marker.get());
    }

    @Test
    void testSeeksToTheMarkerAtTheLastRecordOfThePartition() {
        marker.set(new JournalPosition(0, 49));
        assign(Map.of(P0, 50L));

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(49, consumer.position(P0));
        Assertions.assertEquals(new JournalPosition(0, 49), marker.get(), "The seek must still be checked");
    }

    @Test
    void testSeeksToTheMarkerAtTheFirstRecordOfAPartitionThatStartsAboveZero() {
        marker.set(new JournalPosition(0, 10));
        assign(Map.of(P0, 50L));
        consumer.updateBeginningOffsets(Map.of(P0, 10L));

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(10, consumer.position(P0));
        Assertions.assertEquals(new JournalPosition(0, 10), marker.get(), "The seek must still be checked");
    }

    @Test
    void testScansWhenTheBeginningOffsetsLookupTimesOut() {
        marker.set(new JournalPosition(0, 40));
        assign(Map.of(P0, 50L));
        consumer.setOffsetsException(new TimeoutException("beginning offsets"));

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertNull(marker.get(), "Without a seek there is no position to check");
    }

    @Test
    void testScansWhenTheEndOffsetsLookupTimesOut() {
        marker.set(new JournalPosition(0, 40));
        assign(Map.of(P0, 50L));
        endOffsetsFailure = new TimeoutException("end offsets");

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertNull(marker.get(), "Without a seek there is no position to check");
    }

    @Test
    void testPropagatesAWakeupDuringTheOffsetsLookup() {
        marker.set(new JournalPosition(0, 40));
        assign(Map.of(P0, 50L));
        endOffsetsFailure = new WakeupException();

        SnapshotMarkerSeek listener = listener(false);
        Assertions.assertThrows(WakeupException.class, () -> listener.onPartitionsAssigned(List.of(P0)));

        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertEquals(new JournalPosition(0, 40), marker.get());
    }

    @Test
    void testPropagatesAnInterruptDuringTheOffsetsLookup() {
        marker.set(new JournalPosition(0, 40));
        assign(Map.of(P0, 50L));
        try {
            endOffsetsFailure = new InterruptException("end offsets");

            SnapshotMarkerSeek listener = listener(false);
            Assertions.assertThrows(InterruptException.class, () -> listener.onPartitionsAssigned(List.of(P0)));
        } finally {
            // Creating an InterruptException interrupts the current thread; clear it for the next test.
            Thread.interrupted();
        }

        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertEquals(new JournalPosition(0, 40), marker.get());
    }

    @Test
    void testIgnoresAnAssignmentWithoutTheMarkerPartition() {
        assign(Map.of(P0, 50L));

        listener(false).onPartitionsAssigned(List.of(P0));

        Assertions.assertEquals(0, consumer.position(P0));
    }

    @Test
    void testAcceptsTheMarkerAtTheRecordedPosition() {
        marker.set(new JournalPosition(0, 40));
        SnapshotMarkerSeek listener = subscribeAndAssignP0();

        Assertions.assertTrue(listener.checkRecord(0, 40, true, "snapshot"));

        Assertions.assertEquals(40, consumer.position(P0));
        Assertions.assertNull(marker.get(), "The seek was checked");
    }

    @Test
    void testIgnoresRecordsOfOtherPartitions() {
        SnapshotMarkerSeek listener = listener(false);

        Assertions.assertTrue(listener.checkRecord(0, 3, false, "snapshot"));

        Assertions.assertEquals(new JournalPosition(1, 40), marker.get(), "The seek must still be checked");
    }

    @Test
    void testRewindsWhenTheRecordedPositionDoesNotHoldTheMarker() {
        marker.set(new JournalPosition(0, 40));
        SnapshotMarkerSeek listener = subscribeAndAssignP0();

        Assertions.assertFalse(listener.checkRecord(0, 40, false, "snapshot"));

        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertNull(marker.get());
    }

    @Test
    void testRewindsWhenTheMarkerIsReadAtAnotherOffset() {
        // processRecordsUntilSnapshot reports isMarker for any copy of the marker, wherever it is read.
        marker.set(new JournalPosition(0, 40));
        SnapshotMarkerSeek listener = subscribeAndAssignP0();

        Assertions.assertFalse(listener.checkRecord(0, 41, true, "snapshot"));

        Assertions.assertEquals(0, consumer.position(P0));
        Assertions.assertNull(marker.get());
        // A committed offset above the recorded marker, which a missing rewind would resume from.
        consumer.commitSync(Map.of(P0, new OffsetAndMetadata(45)));
        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0));
        Assertions.assertEquals(0, consumer.position(P0), "Every later assignment must rewind again");
    }

    @Test
    void testStillRewindsWhenARebalanceLandsBeforeTheNextPoll() {
        marker.set(new JournalPosition(0, 40));
        SnapshotMarkerSeek listener = subscribeAndAssignP0();
        // Auto-commit already committed the seek position before the record was read.
        consumer.commitSync(Map.of(P0, new OffsetAndMetadata(40)));

        Assertions.assertFalse(listener.checkRecord(0, 40, false, "snapshot"));
        // An eager rebalance revokes and reassigns the partition, discarding its pending rewind.
        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0));

        Assertions.assertEquals(0, consumer.position(P0),
                "Resuming from the committed offset would skip a marker below it");
    }

    @Test
    void testRewindsWhenTheOffsetsLookupFailsOnAReassignment() {
        marker.set(new JournalPosition(0, 40));
        subscribeAndAssignP0();
        // The rebalance lands before the first record of P0 is checked, after auto-commit stored the seek.
        consumer.commitSync(Map.of(P0, new OffsetAndMetadata(40)));
        endOffsetsFailure = new TimeoutException("end offsets");

        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0));

        Assertions.assertEquals(0, consumer.position(P0),
                "Resuming from the committed offset would skip a marker below it");
        Assertions.assertNull(marker.get(), "Without a seek there is no position to check");
    }

    @Test
    void testStillRewindsWhenASecondRebalanceLandsAfterAFallback() {
        marker.set(new JournalPosition(0, 40));
        subscribeAndAssignP0();
        consumer.commitSync(Map.of(P0, new OffsetAndMetadata(40)));
        endOffsetsFailure = new TimeoutException("end offsets");
        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0));

        // Another rebalance discards the pending rewind before the next poll applies it. The lookup works
        // again, so only the fallback itself can rewind this assignment.
        endOffsetsFailure = null;
        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0));

        Assertions.assertEquals(0, consumer.position(P0),
                "Resuming from the committed offset would skip a marker below it");
    }

    @Test
    void testRewindsWhenAnotherPartitionHoldsRecordsOnAReassignment() {
        marker.set(new JournalPosition(0, 40));
        subscribeAndAssignP0();
        consumer.commitSync(Map.of(P0, new OffsetAndMetadata(40)));
        consumer.updateBeginningOffsets(Map.of(P1, 0L));
        consumer.updateEndOffsets(Map.of(P1, 3L));

        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0, P1));
        Assertions.assertNull(marker.get(), "Without a seek there is no position to check");

        // Another rebalance discards the pending rewind before the next poll applies it.
        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0, P1));

        Assertions.assertEquals(0, consumer.position(P0),
                "Resuming from the committed offset would skip a marker below it");
    }

    @Test
    void testAnEmptyAssignmentDoesNotRewindTheRetainedPartitions() {
        marker.set(new JournalPosition(0, 40));
        SnapshotMarkerSeek listener = subscribeAndAssignP0();
        Assertions.assertFalse(listener.checkRecord(0, 40, false, "snapshot"));
        // The rescan has read past the start of P0.
        consumer.seek(P0, 45);

        // A cooperative rebalance that keeps P0 and adds nothing still calls the listener.
        listener.onPartitionsAssigned(List.of());

        Assertions.assertEquals(0, emptySeekToBeginningCalls);
        Assertions.assertEquals(45, consumer.position(P0));
    }

    @Test
    void testDoesNotRewindOnARebalanceOnceTheMarkerWasFoundByTheRescan() {
        marker.set(new JournalPosition(0, 40));
        boolean[] processed = {false};
        SnapshotMarkerSeek listener = new SnapshotMarkerSeek(consumer, TOPIC, marker, () -> processed[0]);
        subscribeAndAssignP0(listener);
        Assertions.assertFalse(listener.checkRecord(0, 40, false, "snapshot"));
        consumer.seek(P0, 45);
        processed[0] = true;
        consumer.commitSync(Map.of(P0, new OffsetAndMetadata(45)));

        consumer.rebalance(List.of());
        consumer.rebalance(List.of(P0));

        Assertions.assertEquals(45, consumer.position(P0));
    }

    private SnapshotMarkerSeek subscribeAndAssignP0() {
        return subscribeAndAssignP0(listener(false));
    }

    /** Subscribes with the listener and lets it assign P0, which holds offsets 0 to 49. */
    private SnapshotMarkerSeek subscribeAndAssignP0(SnapshotMarkerSeek listener) {
        consumer.subscribe(List.of(TOPIC), listener);
        consumer.updateBeginningOffsets(Map.of(P0, 0L));
        consumer.updateEndOffsets(Map.of(P0, 50L));
        consumer.rebalance(List.of(P0));
        Assertions.assertEquals(40, consumer.position(P0), "The listener seeks to the recorded marker");
        return listener;
    }

    private SnapshotMarkerSeek listener(boolean snapshotProcessed) {
        return new SnapshotMarkerSeek(consumer, TOPIC, marker, () -> snapshotProcessed);
    }

    /** Assigns the partitions, each starting at offset 0 and ending at the given offset. */
    private void assign(Map<TopicPartition, Long> endOffsets) {
        consumer.assign(endOffsets.keySet());
        endOffsets.keySet().forEach(p -> consumer.updateBeginningOffsets(Map.of(p, 0L)));
        consumer.updateEndOffsets(endOffsets);
    }
}
