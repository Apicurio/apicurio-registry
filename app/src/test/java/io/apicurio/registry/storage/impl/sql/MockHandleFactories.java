package io.apicurio.registry.storage.impl.sql;

import io.agroal.api.AgroalDataSource;
import org.slf4j.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.UUID;

import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * Handle factories over a mocked data source, for unit tests of code that uses
 * {@link HandleFactory#afterCommit(Runnable)} or {@link HandleFactory#isInTransaction()}: every transaction
 * gets a mocked connection whose commit, rollback and savepoints succeed.
 */
public final class MockHandleFactories {

    private MockHandleFactories() {
    }

    public static AbstractHandleFactory create() {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        try {
            Connection connection = mock(Connection.class);
            // Lenient: tests under strict stubs may never open a transaction.
            lenient().when(dataSource.getConnection()).thenReturn(connection);
            lenient().when(connection.setSavepoint()).thenReturn(mock(Savepoint.class));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return create(dataSource);
    }

    static AbstractHandleFactory create(AgroalDataSource dataSource) {
        ConnectionRetryConfig config = new ConnectionRetryConfig();
        config.enabled = false;
        // The handle state is a static ThreadLocal keyed by data source id. A unique id keeps a handle
        // that one test leaves behind from leaking into the next test on the same thread.
        String dataSourceId = UUID.randomUUID().toString();
        return new AbstractHandleFactory() {
            {
                initialize(dataSource, dataSourceId, mock(Logger.class), config);
            }

            @Override
            boolean pauseBeforeDeadlockRetry(int attempt) {
                return true;
            }
        };
    }
}
