package io.apicurio.registry.storage.impl.polling;

import io.apicurio.registry.storage.impl.polling.format.FormatVersion;
import io.apicurio.registry.storage.impl.polling.model.Any;
import io.apicurio.registry.storage.impl.polling.model.Type;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AbstractPollingDataSourceManager#recordDeprecatedFormatWarnings}: one
 * warning per source and deprecated version per load, naming the file count and an example path,
 * never one warning per file (every change re-reads every file).
 */
class AbstractPollingDataSourceManagerTest {

    private static class TestManager extends AbstractPollingDataSourceManager<SourceMarker> {
        @Override
        public void start() {
            throw new UnsupportedOperationException("not needed for this test");
        }

        @Override
        public PollingResult<SourceMarker> poll() {
            throw new UnsupportedOperationException("not needed for this test");
        }
    }

    private static PollingDataFile fileWithVersion(String path, FormatVersion version) {
        PollingDataFile file = mock(PollingDataFile.class, CALLS_REAL_METHODS);
        var fileAny = Any.builder().type(Type.ARTIFACT).formatVersion(version).build();
        when(file.getAny()).thenReturn(Optional.of(fileAny));
        when(file.getPath()).thenReturn(path);
        when(file.getSourceId()).thenReturn("test");
        return file;
    }

    /**
     * Guards against a regression to one warning per file: four deprecated files must still produce
     * exactly one warning and one log call (the default for {@code verify(...)}), not four, with the
     * file count and the first path in sorted order.
     */
    @Test
    void oneWarningPerLoadForFourV0Files() {
        TestManager manager = new TestManager();
        manager.log = mock(Logger.class);

        ProcessingState state = new ProcessingState(null, null);
        state.index(fileWithVersion("b.registry.yaml", FormatVersion.V0));
        state.index(fileWithVersion("a.registry.yaml", FormatVersion.V0));
        state.index(fileWithVersion("d.registry.yaml", FormatVersion.V0));
        state.index(fileWithVersion("c.registry.yaml", FormatVersion.V0));

        manager.recordDeprecatedFormatWarnings(state);

        var warning = new DeprecatedFormatWarning("test", FormatVersion.V0, 4, "a.registry.yaml");
        assertEquals(List.of(warning), state.getResult().getWarnings());
        verify(manager.log).warn("[{}] {} Example file: {}", "test", warning.detail(), "a.registry.yaml");
    }

    @Test
    void oneWarningForOneV0FileInAMixedRepository() {
        TestManager manager = new TestManager();
        manager.log = mock(Logger.class);

        ProcessingState state = new ProcessingState(null, null);
        state.index(fileWithVersion("old.registry.yaml", FormatVersion.V0));
        state.index(fileWithVersion("new.registry.yaml", FormatVersion.V1));

        manager.recordDeprecatedFormatWarnings(state);

        assertEquals(List.of(new DeprecatedFormatWarning("test", FormatVersion.V0, 1, "old.registry.yaml")),
                state.getResult().getWarnings());
    }

    @Test
    void noWarningForAV1OnlyRepository() {
        TestManager manager = new TestManager();
        manager.log = mock(Logger.class);

        ProcessingState state = new ProcessingState(null, null);
        state.index(fileWithVersion("a.registry.yaml", FormatVersion.V1));

        manager.recordDeprecatedFormatWarnings(state);

        assertEquals(List.of(), state.getResult().getWarnings());
        // verify(..., never()).warn(anyString(), (Object[]) any()) doesn't match the real varargs
        // call and would pass even if a warning were logged; verifyNoInteractions does fail on it.
        verifyNoInteractions(manager.log);
    }

    /**
     * The warnings describe the files that were read, so a load that then fails reports the same
     * warnings as one that succeeds.
     */
    @Test
    void resultCarriesTheWarningsWhetherTheLoadSucceedsOrFails() {
        TestManager manager = new TestManager();
        manager.log = mock(Logger.class);

        ProcessingState state = new ProcessingState(null, null);
        state.index(fileWithVersion("old.registry.yaml", FormatVersion.V0));
        manager.recordDeprecatedFormatWarnings(state);
        var warnings = List.of(new DeprecatedFormatWarning("test", FormatVersion.V0, 1, "old.registry.yaml"));

        var succeeded = state.getResult();
        assertTrue(succeeded.isSuccessful());
        assertEquals(warnings, succeeded.getWarnings());

        state.recordError("old.registry.yaml: invalid content");

        var failed = state.getResult();
        assertFalse(failed.isSuccessful());
        assertEquals(List.of(new PollingError("old.registry.yaml: invalid content")), failed.getErrors());
        assertEquals(warnings, failed.getWarnings());
    }
}
