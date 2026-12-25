package io.apicurio.registry.storage.impl.polling;

import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Logger;

import io.apicurio.registry.storage.impl.polling.format.FormatVersion;
import io.apicurio.registry.storage.impl.polling.sql.BlueSqlStorage;
import io.apicurio.registry.storage.impl.polling.sql.GreenSqlStorage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AbstractPollingRegistryStorageTest {

    @Mock
    private PollingStorageConfig pollingConfig;

    @Mock
    private PollingDataSourceManager<TestMarker> pollingDataSourceManager;

    @Mock
    private BlueSqlStorage blue;

    @Mock
    private GreenSqlStorage green;

    @Mock
    private Logger log;

    private TestStorage storage;

    @BeforeEach
    void setUp() throws Exception {
        when(pollingConfig.getStorageName()).thenReturn("test");
        when(pollingConfig.getPollPeriod()).thenReturn(Duration.ZERO);

        storage = new TestStorage();

        setField("pollingConfig", pollingConfig);
        setField("pollingDataSourceManager", pollingDataSourceManager);
        setField("blue", blue);
        setField("green", green);
        setField("log", log);
        setField("active", green);
        setField("inactive", blue);
        setField("initialized", true);
        setField(
                "debouncer",
                new Debouncer<PollingResult<TestMarker>>(
                        Duration.ZERO,
                        Duration.ZERO
                )
        );
    }

    /*
     * This test intentionally uses reflection to inject the private dependencies of
     * AbstractPollingRegistryStorage. The test targets the abstract polling failure
     * and recovery path directly and needs deterministic control over poll() failures.
     * The existing GitOpsStatusTest covers the same behavior through the full Quarkus
     * GitOps integration setup.
     */
    private void setField(String name, Object value) throws Exception {
        Field field = AbstractPollingRegistryStorage.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(storage, value);
    }

    @Test
    void pollFailureIsReported() throws Exception {
        when(pollingDataSourceManager.poll())
                .thenThrow(new RuntimeException());

        storage.refresh();

        assertEquals(
                PollingStorageStatus.SyncState.ERROR,
                storage.status().getSyncState()
        );
        assertTrue(
                storage.status().getErrors().get(0).detail()
                        .contains("RuntimeException")
        );
        assertTrue(storage.status().getLastSyncAttempt() != null);
    }

    @Test
    void successfulPollClearsError() throws Exception {
        when(pollingDataSourceManager.poll())
                .thenThrow(new RuntimeException())
                .thenReturn(PollingResult.noChanges(new TestMarker()));

        storage.refresh();

        assertEquals(
                PollingStorageStatus.SyncState.ERROR,
                storage.status().getSyncState()
        );

        storage.refresh();

        assertEquals(
                PollingStorageStatus.SyncState.IDLE,
                storage.status().getSyncState()
        );
        assertEquals(
                Collections.emptyList(),
                storage.status().getErrors()
        );
    }

    @Test
    void loadErrorSurvivesSuccessfulPollWithNoChanges() throws Exception {
        final var changesResult = PollingResult.withChanges(
                new TestMarker(), List.of(), () -> { });
        final var loadError = new PollingError("artifact.yaml: invalid content");

        when(pollingDataSourceManager.poll())
                .thenReturn(changesResult)
                .thenReturn(PollingResult.noChanges(new TestMarker()));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.failure(List.of(loadError), List.of()));

        // Poll #1: changes detected, load fails with data error
        storage.refresh();

        assertEquals(PollingStorageStatus.SyncState.ERROR, storage.status().getSyncState());
        assertEquals(1, storage.status().getErrors().size());
        assertEquals("artifact.yaml: invalid content", storage.status().getErrors().get(0).detail());

        // Poll #2: succeeds with no changes — load error must persist
        storage.refresh();

        assertEquals(PollingStorageStatus.SyncState.ERROR, storage.status().getSyncState());
        assertEquals(1, storage.status().getErrors().size());
        assertEquals("artifact.yaml: invalid content", storage.status().getErrors().get(0).detail());
    }

    @Test
    void loadErrorAndWarningsSurvivePollFailureAndRecovery() throws Exception {
        final var changesResult = PollingResult.withChanges(
                new TestMarker(), List.of(), () -> { });
        final var loadError = new PollingError("artifact.yaml: invalid content");
        final var warning = new DeprecatedFormatWarning("repo-a", FormatVersion.V0, 1, "artifact.yaml");

        when(pollingDataSourceManager.poll())
                .thenReturn(changesResult)
                .thenThrow(new RuntimeException("network"))
                .thenReturn(PollingResult.noChanges(new TestMarker()));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.failure(List.of(loadError), List.of(warning)));

        // Poll #1: changes detected, load fails with data error; its warning is reported with it
        storage.refresh();

        assertEquals(PollingStorageStatus.SyncState.ERROR, storage.status().getSyncState());
        assertEquals(1, storage.status().getErrors().size());
        assertEquals("artifact.yaml: invalid content", storage.status().getErrors().get(0).detail());
        assertEquals(List.of(warning), storage.status().getWarnings());

        // Poll #2: poll itself fails — load error preserved alongside poll error; no files were
        // processed, so the warning stays
        storage.refresh();

        assertEquals(PollingStorageStatus.SyncState.ERROR, storage.status().getSyncState());
        assertEquals(2, storage.status().getErrors().size());
        assertEquals("artifact.yaml: invalid content", storage.status().getErrors().get(0).detail());
        assertTrue(storage.status().getErrors().get(1).detail().contains("Poll failed"));
        assertEquals(List.of(warning), storage.status().getWarnings());

        // Poll #3: poll recovers — must stay ERROR with load error, not IDLE, still with its warning
        storage.refresh();

        assertEquals(PollingStorageStatus.SyncState.ERROR, storage.status().getSyncState());
        assertEquals(1, storage.status().getErrors().size());
        assertEquals("artifact.yaml: invalid content", storage.status().getErrors().get(0).detail());
        assertEquals(List.of(warning), storage.status().getWarnings());
    }

    @Test
    void transientLoadFailureLeavesWarningsOfTheLastProcessedLoad() throws Exception {
        final var rejectedChanges = PollingResult.withChanges(
                new TestMarker(), List.of(), () -> { });
        final var retriedChanges = PollingResult.withChanges(
                new TestMarker(), List.of(), () -> { });
        final var loadError = new PollingError("artifact.yaml: invalid content");
        final var warning = new DeprecatedFormatWarning("repo-a", FormatVersion.V0, 1, "artifact.yaml");

        when(pollingDataSourceManager.poll())
                .thenReturn(rejectedChanges)
                .thenReturn(retriedChanges);
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.failure(List.of(loadError), List.of(warning)))
                .thenThrow(new RuntimeException("database unavailable"));

        storage.refresh();
        storage.refresh();

        // The transient error replaces the load error, but that load returned no result, so the warning stays
        assertEquals(PollingStorageStatus.SyncState.ERROR, storage.status().getSyncState());
        assertEquals(List.of(new PollingError("Transient error: database unavailable")), storage.status().getErrors());
        assertEquals(List.of(warning), storage.status().getWarnings());
    }

    @Test
    void successfulLoadReplacesWarningsOnlyWhenItIsPublished() throws Exception {
        final var rejectedChanges = PollingResult.withChanges(
                new TestMarker(), List.of(), () -> { });
        final var publishedChanges = PollingResult.withChanges(
                new TestMarker(), List.of(), () -> { });
        final var rejectedError = new PollingError("artifact.yaml: invalid content");
        final var rejectedWarning = new DeprecatedFormatWarning("repo-a", FormatVersion.V0, 2, "a.yaml");
        final var publishedWarning = new DeprecatedFormatWarning("repo-a", FormatVersion.V0, 1, "b.yaml");

        when(pollingDataSourceManager.poll())
                .thenReturn(rejectedChanges)
                .thenReturn(publishedChanges);
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.failure(List.of(rejectedError), List.of(rejectedWarning)))
                .thenReturn(PollingProcessingResult.success(1, 1, 1, List.of(publishedWarning)));

        // Refresh #1: the first load is rejected
        storage.refresh();

        assertEquals(List.of(rejectedError), storage.status().getErrors());
        assertEquals(List.of(rejectedWarning), storage.status().getWarnings());

        // Refresh #2: the second load succeeds; it is published on the next refresh, so the status
        // still describes the rejected load
        storage.refresh();

        assertEquals(List.of(rejectedError), storage.status().getErrors());
        assertEquals(List.of(rejectedWarning), storage.status().getWarnings());

        // Refresh #3: the second load is published, clearing the error and replacing the warning
        storage.refresh();

        assertEquals(PollingStorageStatus.SyncState.IDLE, storage.status().getSyncState());
        assertEquals(List.of(), storage.status().getErrors());
        assertEquals(List.of(publishedWarning), storage.status().getWarnings());
    }

    @Test
    void notReadyBeforeFirstSuccessfulLoad() throws Exception {
        when(pollingDataSourceManager.poll())
                .thenReturn(PollingResult.noChanges(new TestMarker()));

        storage.refresh();

        assertFalse(storage.isReady());
    }

    @Test
    void readyShortlyAfterASuccessfulLoad() throws Exception {
        when(pollingConfig.getStaleAfter()).thenReturn(Duration.ofMinutes(5));
        when(pollingConfig.isStaleReadinessEnabled()).thenReturn(true);
        when(pollingDataSourceManager.poll())
                .thenReturn(PollingResult.withChanges(new TestMarker(), List.of(), () -> { }));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.success(0, 0, 0, List.of()));

        // First refresh: polls, loads into the inactive storage, moves to READY_TO_SWITCH.
        // Second refresh: performs the blue-green switch itself, which is what sets isReady.
        storage.refresh();
        storage.refresh();

        assertTrue(storage.isReady());
    }

    @Test
    void notReadyOnceTheLastSuccessfulPollIsOlderThanStaleAfter() throws Exception {
        when(pollingConfig.getStaleAfter()).thenReturn(Duration.ofMinutes(5));
        when(pollingConfig.isStaleReadinessEnabled()).thenReturn(true);
        when(pollingDataSourceManager.poll())
                .thenReturn(PollingResult.withChanges(new TestMarker(), List.of(), () -> { }));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.success(0, 0, 0, List.of()));

        storage.refresh();
        storage.refresh();
        assertTrue(storage.isReady());

        // Simulate time passing with no further successful poll: back-date lastSuccessfulPoll
        // past the stale-after threshold, as a dead sidecar or an unreachable Git remote would --
        // in either case, pollingDataSourceManager.poll() itself stops completing successfully.
        setField("lastSuccessfulPoll", Instant.now().minus(Duration.ofMinutes(10)));

        assertFalse(storage.isReady());
    }

    @Test
    void readyAgainOnceTheSourceIsPollableAgain() throws Exception {
        when(pollingConfig.getStaleAfter()).thenReturn(Duration.ofMinutes(5));
        when(pollingConfig.isStaleReadinessEnabled()).thenReturn(true);
        when(pollingDataSourceManager.poll())
                .thenReturn(PollingResult.withChanges(new TestMarker(), List.of(), () -> { }))
                .thenReturn(PollingResult.noChanges(new TestMarker()));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.success(0, 0, 0, List.of()));

        storage.refresh();
        storage.refresh();
        assertTrue(storage.isReady());

        // The source stopped being pollable for a while, as a dead sidecar or an unreachable
        // remote would cause...
        setField("lastSuccessfulPoll", Instant.now().minus(Duration.ofMinutes(10)));
        assertFalse(storage.isReady());

        // ...and then recovers: the next successful poll (even with no changes) should bring
        // readiness back immediately, not require a fresh data load first.
        storage.refresh();
        assertTrue(storage.isReady());
    }

    @Test
    void stillReadyWhenIdleButPollingKeepsSucceeding() throws Exception {
        // A source with nothing new to report for longer than stale-after is not the same as a
        // source that has stopped working: this is the case the staleness check must not flag,
        // which it did before it was based on lastSuccessfulPoll rather than on
        // status.getLastSuccessfulSync() (which only advances on a switch, i.e. when there WERE
        // changes to load).
        when(pollingConfig.getStaleAfter()).thenReturn(Duration.ofMinutes(5));
        when(pollingConfig.isStaleReadinessEnabled()).thenReturn(true);
        when(pollingDataSourceManager.poll())
                .thenReturn(PollingResult.withChanges(new TestMarker(), List.of(), () -> { }))
                .thenReturn(PollingResult.noChanges(new TestMarker()));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.success(0, 0, 0, List.of()));

        storage.refresh();
        storage.refresh();
        assertTrue(storage.isReady());

        // The last switch, i.e. status's lastSuccessfulSync field, is old, but polling has kept
        // succeeding with no changes ever since; the next refresh call below updates
        // lastSuccessfulPoll.
        setField("status", storage.status().toBuilder()
                .lastSuccessfulSync(Instant.now().minus(Duration.ofMinutes(10)))
                .build());
        storage.refresh();

        assertTrue(storage.isReady());
    }

    @Test
    void stalenessCheckCanBeDisabled() throws Exception {
        when(pollingConfig.isStaleReadinessEnabled()).thenReturn(false);
        when(pollingDataSourceManager.poll())
                .thenReturn(PollingResult.withChanges(new TestMarker(), List.of(), () -> { }));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.success(0, 0, 0, List.of()));

        storage.refresh();
        storage.refresh();
        assertTrue(storage.isReady());

        setField("lastSuccessfulPoll", Instant.now().minus(Duration.ofMinutes(10)));

        // Disabled: readiness depends only on the initial load having completed, same as
        // before the stale-after check existed.
        assertTrue(storage.isReady());
    }

    @Test
    void stillAliveWhileStale() throws Exception {
        when(pollingConfig.getStaleAfter()).thenReturn(Duration.ofMinutes(5));
        when(pollingConfig.isStaleReadinessEnabled()).thenReturn(true);
        when(pollingDataSourceManager.poll())
                .thenReturn(PollingResult.withChanges(new TestMarker(), List.of(), () -> { }));
        when(pollingDataSourceManager.process(any(), any()))
                .thenReturn(PollingProcessingResult.success(0, 0, 0, List.of()));

        storage.refresh();
        storage.refresh();
        setField("lastSuccessfulPoll", Instant.now().minus(Duration.ofMinutes(10)));

        assertFalse(storage.isReady());
        // isAlive() is not affected by staleness: a stale sync source means the data may be
        // out of date, not that the registry process itself is broken. See isAlive()'s javadoc.
        assertTrue(storage.isAlive());
    }

    private static class TestStorage extends AbstractPollingRegistryStorage<TestMarker> {

        void refresh() {
            tryRefresh();
        }

        PollingStorageStatus status() {
            return getStatus();
        }

        @Override
        public void initialize() {
            // Test initialization is performed through reflection in setUp().
        }
    }

    private record TestMarker() implements SourceMarker {

        @Override
        public Map<String, String> toSources() {
            return Collections.emptyMap();
        }

        @Override
        public Instant getCommitTime() {
            return Instant.EPOCH;
        }
    }
}
