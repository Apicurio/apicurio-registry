package io.apicurio.registry.storage.impl.sql;

import io.agroal.api.AgroalDataSource;
import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.storage.impl.sql.jdb.HandleCallback;
import io.apicurio.registry.storage.impl.sql.jdb.RuntimeSqlException;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransactionRollbackException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AbstractHandleFactoryTest {

    @Test
    void shouldPropagateCommitFailureAfterClosingConnection() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        SQLException commitFailure = new SQLException("commit failed");
        when(dataSource.getConnection()).thenReturn(connection);
        doThrow(commitFailure).when(connection).commit();
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<Void, RuntimeException> callback = handle -> null;

        RegistryStorageException thrown = assertThrows(RegistryStorageException.class,
                () -> factory.withHandle(callback));

        assertSame(commitFailure, thrown.getCause());
        verify(connection).commit();
        verify(connection).close();
    }

    @Test
    void shouldPreserveCallbackFailureWhenRollbackFails() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        SQLException rollbackFailure = new SQLException("rollback failed");
        RuntimeException callbackFailure = new IllegalStateException("callback failed");
        when(dataSource.getConnection()).thenReturn(connection);
        doThrow(rollbackFailure).when(connection).rollback();
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<Void, RuntimeException> callback = handle -> {
            throw callbackFailure;
        };

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> factory.withHandle(callback));

        assertSame(callbackFailure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(rollbackFailure, thrown.getSuppressed()[0].getCause());
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void shouldPropagateRollbackFailureWhenCallbackSucceeds() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        SQLException rollbackFailure = new SQLException("rollback failed");
        when(dataSource.getConnection()).thenReturn(connection);
        doThrow(rollbackFailure).when(connection).rollback();
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<String, RuntimeException> dryRun = handle -> {
            handle.setRollback(true);
            return "dry-run";
        };

        RegistryStorageException thrown = assertThrows(RegistryStorageException.class,
                () -> factory.withHandle(dryRun));

        assertSame(rollbackFailure, thrown.getCause());
        verify(connection, never()).commit();
        verify(connection).close();
    }

    @Test
    void shouldPropagateCheckedCallbackFailureAfterRollback() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        Exception callbackFailure = new Exception("callback failed");
        when(dataSource.getConnection()).thenReturn(connection);

        Exception thrown = assertThrows(Exception.class,
                () -> factory(dataSource).withHandle((HandleCallback<Void, Exception>) handle -> {
                    throw callbackFailure;
                }));

        assertSame(callbackFailure, thrown);
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void shouldResetHandleAfterConnectionCloseFailure() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection firstConnection = mock(Connection.class);
        Connection secondConnection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection);
        doThrow(new SQLException("close failed")).when(firstConnection).close();

        AbstractHandleFactory factory = factory(dataSource);

        assertEquals("first", factory.withHandle((HandleCallback<String, RuntimeException>) handle -> "first"));
        assertEquals("second", factory.withHandle((HandleCallback<String, RuntimeException>) handle -> "second"));

        verify(dataSource, times(2)).getConnection();
        verify(firstConnection).close();
        verify(secondConnection).close();
    }

    @Test
    void shouldRollbackWhenCallbackThrowsError() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        StackOverflowError callbackFailure = new StackOverflowError("callback failed");
        when(dataSource.getConnection()).thenReturn(connection);
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<Void, RuntimeException> callback = handle -> {
            throw callbackFailure;
        };

        StackOverflowError thrown = assertThrows(StackOverflowError.class,
                () -> factory.withHandle(callback));

        assertSame(callbackFailure, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        verify(connection).rollback();
        verify(connection, never()).commit();
        verify(connection).close();
    }

    @Test
    void shouldAttachRollbackFailureToCallbackError() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        SQLException rollbackFailure = new SQLException("rollback failed");
        StackOverflowError callbackFailure = new StackOverflowError("callback failed");
        when(dataSource.getConnection()).thenReturn(connection);
        doThrow(rollbackFailure).when(connection).rollback();
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<Void, RuntimeException> callback = handle -> {
            throw callbackFailure;
        };

        StackOverflowError thrown = assertThrows(StackOverflowError.class,
                () -> factory.withHandle(callback));

        assertSame(callbackFailure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertInstanceOf(RegistryStorageException.class, thrown.getSuppressed()[0]);
        assertSame(rollbackFailure, thrown.getSuppressed()[0].getCause());
        verify(connection, never()).commit();
        verify(connection).close();
    }

    @Test
    void shouldRollbackOuterTransactionWhenNestedCallbackThrowsError() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        AbstractHandleFactory factory = factory(dataSource);
        StackOverflowError nestedError = new StackOverflowError("nested callback failed");
        HandleCallback<Void, RuntimeException> nested = handle -> {
            throw nestedError;
        };
        // The outer callback swallows the nested failure and returns normally, so only the nested
        // call can have marked the shared handle for rollback. The transaction is rolled back, and the
        // outermost call reports it instead of returning as if it had committed.
        HandleCallback<String, RuntimeException> outer = handle -> {
            try {
                factory.withHandle(nested);
            } catch (StackOverflowError e) {
                return "nested call failed";
            }
            return "nested call succeeded";
        };

        RegistryStorageException thrown = assertThrows(RegistryStorageException.class,
                () -> factory.withHandle(outer));

        assertSame(nestedError, thrown.getCause());

        verify(dataSource, times(1)).getConnection();
        verify(connection, times(1)).rollback();
        verify(connection, never()).commit();
        verify(connection, times(1)).close();
    }

    @Test
    void shouldCloseConnectionWhenDisablingAutoCommitFails() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection failedConnection = mock(Connection.class);
        Connection nextConnection = mock(Connection.class);
        SQLException setupFailure = new SQLException("setAutoCommit failed");
        when(dataSource.getConnection()).thenReturn(failedConnection, nextConnection);
        doThrow(setupFailure).when(failedConnection).setAutoCommit(false);
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<String, RuntimeException> callback = handle -> "done";

        RegistryStorageException thrown = assertThrows(RegistryStorageException.class,
                () -> factory.withHandle(callback));

        assertSame(setupFailure, thrown.getCause());
        verify(failedConnection).close();
        verify(failedConnection, never()).rollback();
        verify(failedConnection, never()).commit();
        assertEquals("done", factory.withHandle(callback));
        verify(nextConnection).commit();
        verify(nextConnection).close();
    }

    @Test
    void shouldKeepAutoCommitFailureWhenCloseAlsoFails() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        SQLException setupFailure = new SQLException("setAutoCommit failed");
        SQLException closeFailure = new SQLException("close failed");
        when(dataSource.getConnection()).thenReturn(connection);
        doThrow(setupFailure).when(connection).setAutoCommit(false);
        doThrow(closeFailure).when(connection).close();
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<String, RuntimeException> callback = handle -> "done";

        RegistryStorageException thrown = assertThrows(RegistryStorageException.class,
                () -> factory.withHandle(callback));

        assertSame(setupFailure, thrown.getCause());
        assertEquals(1, setupFailure.getSuppressed().length);
        assertSame(closeFailure, setupFailure.getSuppressed()[0]);
    }

    @Test
    void shouldCloseConnectionAndResetHandleWhenCommitThrowsError() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection firstConnection = mock(Connection.class);
        Connection secondConnection = mock(Connection.class);
        StackOverflowError commitFailure = new StackOverflowError("commit failed");
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection);
        doThrow(commitFailure).when(firstConnection).commit();
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<String, RuntimeException> callback = handle -> "done";

        StackOverflowError thrown = assertThrows(StackOverflowError.class,
                () -> factory.withHandle(callback));

        assertSame(commitFailure, thrown);
        verify(firstConnection).close();
        assertEquals("done", factory.withHandle(callback));
        verify(dataSource, times(2)).getConnection();
        verify(secondConnection).commit();
        verify(secondConnection).close();
    }

    @Test
    void shouldCloseConnectionAndResetHandleWhenRollbackThrowsError() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection firstConnection = mock(Connection.class);
        Connection secondConnection = mock(Connection.class);
        StackOverflowError rollbackFailure = new StackOverflowError("rollback failed");
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection);
        doThrow(rollbackFailure).when(firstConnection).rollback();
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<String, RuntimeException> failingCallback = handle -> {
            throw new IllegalStateException("callback failed");
        };
        HandleCallback<String, RuntimeException> callback = handle -> "done";

        StackOverflowError thrown = assertThrows(StackOverflowError.class,
                () -> factory.withHandle(failingCallback));

        assertSame(rollbackFailure, thrown);
        verify(firstConnection).rollback();
        verify(firstConnection, never()).commit();
        verify(firstConnection).close();
        assertEquals("done", factory.withHandle(callback));
        verify(dataSource, times(2)).getConnection();
        verify(secondConnection).commit();
        verify(secondConnection).close();
    }

    @Test
    void shouldClassifyDeadlockExceptionsAcrossDialects() {
        SQLException mysqlDeadlock = new SQLTransactionRollbackException(
                "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213);
        SQLException mysqlVendorCodeOnly = new SQLException("Deadlock found", null, 1213);
        SQLException postgresDeadlock = new SQLException("deadlock detected", "40P01", 0);
        SQLException mssqlDeadlock = new SQLException("Transaction was deadlocked", "40001", 1205);
        SQLException nextChain = new SQLException("wrapper", "HY000", 0);
        nextChain.setNextException(mysqlDeadlock);

        assertTrue(AbstractHandleFactory.isDeadlock(mysqlDeadlock));
        assertTrue(AbstractHandleFactory.isDeadlock(new RuntimeSqlException(mysqlDeadlock)));
        assertTrue(AbstractHandleFactory.isDeadlock(new RegistryStorageException(mysqlDeadlock)));
        assertTrue(AbstractHandleFactory.isDeadlock(mysqlVendorCodeOnly));
        assertTrue(AbstractHandleFactory.isDeadlock(postgresDeadlock));
        assertTrue(AbstractHandleFactory.isDeadlock(mssqlDeadlock));
        assertTrue(AbstractHandleFactory.isDeadlock(nextChain));

        SQLException mysqlLockWaitTimeout = new SQLTransactionRollbackException(
                "Lock wait timeout exceeded", "41000", 1205);
        SQLException mysqlDuplicateKey = new SQLException("Duplicate entry 'x' for key 'PRIMARY'", "23000", 1062);
        SQLException postgresUniqueViolation = new SQLException("duplicate key value", "23505", 0);
        SQLException connectionError = new SQLException("Connection refused", "08001", 0);

        assertFalse(AbstractHandleFactory.isDeadlock(mysqlLockWaitTimeout));
        assertFalse(AbstractHandleFactory.isDeadlock(mysqlDuplicateKey));
        assertFalse(AbstractHandleFactory.isDeadlock(postgresUniqueViolation));
        assertFalse(AbstractHandleFactory.isDeadlock(connectionError));
        assertFalse(AbstractHandleFactory.isDeadlock(new IllegalStateException("not a sql error")));
        assertFalse(AbstractHandleFactory.isDeadlock(null));
    }

    @Test
    void shouldRetryTransactionOnMysqlDeadlockAndSucceed() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection firstConnection = mock(Connection.class);
        Connection secondConnection = mock(Connection.class);
        Connection thirdConnection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection, thirdConnection);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger attempts = new AtomicInteger();

        String result = factory.withHandle((HandleCallback<String, RuntimeException>) handle -> {
            if (attempts.incrementAndGet() < 3) {
                throw new RuntimeSqlException(new SQLTransactionRollbackException(
                        "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213));
            }
            return "committed";
        });

        assertEquals("committed", result);
        assertEquals(3, attempts.get());
        verify(dataSource, times(3)).getConnection();
        verify(firstConnection).rollback();
        verify(firstConnection, never()).commit();
        verify(firstConnection).close();
        verify(secondConnection).rollback();
        verify(secondConnection, never()).commit();
        verify(secondConnection).close();
        verify(thirdConnection).commit();
        verify(thirdConnection, never()).rollback();
        verify(thirdConnection).close();
    }

    @Test
    void shouldStopRetryingDeadlockAfterMaxAttempts() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger attempts = new AtomicInteger();
        RuntimeSqlException deadlock = new RuntimeSqlException(new SQLTransactionRollbackException(
                "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213));

        RuntimeSqlException thrown = assertThrows(RuntimeSqlException.class,
                () -> factory.withHandle((HandleCallback<Void, RuntimeException>) handle -> {
                    attempts.incrementAndGet();
                    throw deadlock;
                }));

        int expectedAttempts = AbstractHandleFactory.MAX_DEADLOCK_RETRIES + 1;
        assertSame(deadlock, thrown);
        assertEquals(expectedAttempts, attempts.get());
        verify(dataSource, times(expectedAttempts)).getConnection();
        verify(connection, times(expectedAttempts)).rollback();
        verify(connection, never()).commit();
        verify(connection, times(expectedAttempts)).close();
    }

    @Test
    void shouldNotRetryNonDeadlockSqlExceptions() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger attempts = new AtomicInteger();
        RuntimeSqlException duplicateKey = new RuntimeSqlException(
                new SQLException("Duplicate entry 'g' for key 'PRIMARY'", "23000", 1062));

        RuntimeSqlException thrown = assertThrows(RuntimeSqlException.class,
                () -> factory.withHandle((HandleCallback<Void, RuntimeException>) handle -> {
                    attempts.incrementAndGet();
                    throw duplicateKey;
                }));

        assertSame(duplicateKey, thrown);
        assertEquals(1, attempts.get());
        verify(dataSource, times(1)).getConnection();
        verify(connection, times(1)).rollback();
        verify(connection, never()).commit();
        verify(connection, times(1)).close();
    }

    @Test
    void shouldUnwindNestedDeadlockAndRetryOutermostTransaction() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection firstConnection = mock(Connection.class);
        Connection secondConnection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger outerAttempts = new AtomicInteger();
        AtomicInteger nestedAttempts = new AtomicInteger();

        String result = factory.withHandle((HandleCallback<String, RuntimeException>) outerHandle -> {
            int attempt = outerAttempts.incrementAndGet();
            return factory.withHandle((HandleCallback<String, RuntimeException>) nestedHandle -> {
                nestedAttempts.incrementAndGet();
                if (attempt == 1) {
                    throw new RuntimeSqlException(new SQLTransactionRollbackException(
                            "Deadlock found when trying to get lock; try restarting transaction", "40001",
                            1213));
                }
                return "ok";
            });
        });

        assertEquals("ok", result);
        assertEquals(2, outerAttempts.get());
        assertEquals(2, nestedAttempts.get());
        verify(dataSource, times(2)).getConnection();
        verify(firstConnection).rollback();
        verify(firstConnection, never()).commit();
        verify(firstConnection).close();
        verify(secondConnection).commit();
        verify(secondConnection).close();
    }

    @Test
    void caughtFailureOfACallInsideAUnitOfWorkRollsBackToItsSavepointAndCommitsTheUnit() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        Savepoint savepoint = mock(Savepoint.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.setSavepoint()).thenReturn(savepoint);
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<Void, RuntimeException> failingCall = handle -> {
            throw new IllegalStateException("not found");
        };

        String result = factory.inUnitOfWork(() -> {
            assertThrows(IllegalStateException.class, () -> factory.withHandle(failingCall));
            return "done";
        });

        assertEquals("done", result);
        verify(connection).rollback(savepoint);
        verify(connection).commit();
        verify(connection, never()).rollback();
        verify(connection).close();
    }

    @Test
    void unitOfWorkFailsWhenACaughtFailureCouldNotBeRolledBackToItsSavepoint() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        Savepoint savepoint = mock(Savepoint.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.setSavepoint()).thenReturn(savepoint);
        doThrow(new SQLException("savepoint does not exist")).when(connection).rollback(savepoint);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger attempts = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException("not found");
        HandleCallback<Void, RuntimeException> failingCall = handle -> {
            throw failure;
        };

        RegistryStorageException thrown = assertThrows(RegistryStorageException.class,
                () -> factory.inUnitOfWork(() -> {
                    attempts.incrementAndGet();
                    assertThrows(IllegalStateException.class, () -> factory.withHandle(failingCall));
                    return "done";
                }));

        assertEquals("The transaction was rolled back after a failed statement could not be undone on its own.",
                thrown.getMessage());
        assertSame(failure, thrown.getCause());
        // Not a deadlock, so the unit is not retried.
        assertEquals(1, attempts.get());
        verify(dataSource, times(1)).getConnection();
        verify(connection).rollback();
        verify(connection, never()).commit();
        verify(connection).close();
    }

    @Test
    void caughtDeadlockInsideAUnitOfWorkRollsBackTheUnitAndRunsTheWholeWorkAgain() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection firstConnection = mock(Connection.class);
        Connection secondConnection = mock(Connection.class);
        Savepoint savepoint = mock(Savepoint.class);
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection);
        // Rolling back to the savepoint reports no error, as on SQL Server after a deadlock (the whole
        // transaction is already gone) or on PostgreSQL.
        when(firstConnection.setSavepoint()).thenReturn(savepoint);
        when(secondConnection.setSavepoint()).thenReturn(savepoint);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger workRuns = new AtomicInteger();

        String result = factory.inUnitOfWork(() -> {
            int run = workRuns.incrementAndGet();
            factory.withHandle((HandleCallback<Void, RuntimeException>) handle -> null);
            try {
                factory.withHandle((HandleCallback<Void, RuntimeException>) handle -> {
                    if (run == 1) {
                        throw new RuntimeSqlException(new SQLException(
                                "Transaction was deadlocked on lock resources with another process and has been "
                                        + "chosen as the deadlock victim. Rerun the transaction.",
                                "40001", 1205));
                    }
                    return null;
                });
            } catch (RuntimeSqlException e) {
                // Handled like an expected failure by the work: the unit must still not commit.
                return "ignored the deadlock";
            }
            return "committed";
        });

        assertEquals("committed", result);
        assertEquals(2, workRuns.get());
        verify(firstConnection).rollback(savepoint);
        verify(firstConnection).rollback();
        verify(firstConnection, never()).commit();
        verify(firstConnection).close();
        verify(secondConnection).commit();
        verify(secondConnection, never()).rollback();
        verify(secondConnection).close();
    }

    @Test
    void deadlockEscapingAUnitOfWorkRunsTheWholeWorkAgain() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection firstConnection = mock(Connection.class);
        Connection secondConnection = mock(Connection.class);
        Savepoint savepoint = mock(Savepoint.class);
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection);
        when(firstConnection.setSavepoint()).thenReturn(savepoint);
        when(secondConnection.setSavepoint()).thenReturn(savepoint);
        // InnoDB rolls back the whole transaction on deadlock, so the savepoint is gone.
        doThrow(new SQLException("savepoint does not exist")).when(firstConnection).rollback(savepoint);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger workRuns = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();

        String result = factory.inUnitOfWork(() -> {
            int run = workRuns.incrementAndGet();
            factory.withHandle((HandleCallback<Void, RuntimeException>) handle -> {
                calls.incrementAndGet();
                return null;
            });
            return factory.withHandle((HandleCallback<String, RuntimeException>) handle -> {
                calls.incrementAndGet();
                if (run == 1) {
                    throw new RuntimeSqlException(new SQLTransactionRollbackException(
                            "Deadlock found when trying to get lock; try restarting transaction", "40001",
                            1213));
                }
                return "committed";
            });
        });

        assertEquals("committed", result);
        assertEquals(2, workRuns.get());
        assertEquals(4, calls.get());
        verify(firstConnection).rollback();
        verify(firstConnection, never()).commit();
        verify(firstConnection).close();
        verify(secondConnection).commit();
        verify(secondConnection, never()).rollback();
        verify(secondConnection).close();
    }

    @Test
    void callsOutsideUnitsOfWorkUseNoSavepoints() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        AbstractHandleFactory factory = factory(dataSource);
        HandleCallback<Void, RuntimeException> failingCall = handle -> {
            throw new IllegalStateException("not found");
        };

        factory.withHandleNoException(handle -> {
            assertThrows(IllegalStateException.class, () -> factory.withHandle(failingCall));
        });

        // Unchanged behaviour: a failed nested call rolls back the whole transaction.
        verify(connection, never()).setSavepoint();
        verify(connection).rollback();
        verify(connection, never()).commit();
    }

    private AbstractHandleFactory factory(AgroalDataSource dataSource) {
        return MockHandleFactories.create(dataSource);
    }

    private static RuntimeSqlException deadlock() {
        return new RuntimeSqlException(new SQLTransactionRollbackException(
                "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213));
    }

    private static Connection connectionWithSavepoints(AgroalDataSource dataSource) throws SQLException {
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.setSavepoint()).thenReturn(mock(Savepoint.class));
        return connection;
    }

    @Test
    void afterCommitRunsNowWithoutATransaction() {
        AbstractHandleFactory factory = MockHandleFactories.create();
        List<String> ran = new ArrayList<>();

        factory.afterCommit(() -> ran.add("action"));

        assertEquals(List.of("action"), ran);
        assertFalse(factory.isInTransaction());
    }

    @Test
    void afterCommitActionsRunOnceTheUnitHasCommitted() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = connectionWithSavepoints(dataSource);
        AbstractHandleFactory factory = factory(dataSource);
        List<String> ran = new ArrayList<>();

        factory.inUnitOfWork(() -> {
            factory.withHandle(handle -> {
                factory.afterCommit(() -> {
                    // Runs after the commit, with no transaction left open on this thread.
                    assertFalse(factory.isInTransaction());
                    ran.add("first");
                });
                return null;
            });
            factory.afterCommit(() -> ran.add("second"));
            assertTrue(factory.isInUnitOfWork());
            assertEquals(List.of(), ran);
            return null;
        });

        assertEquals(List.of("first", "second"), ran);
        verify(connection).commit();
        assertFalse(factory.isInUnitOfWork());
    }

    @Test
    void afterCommitActionsAreDroppedWhenTheUnitRollsBack() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = connectionWithSavepoints(dataSource);
        AbstractHandleFactory factory = factory(dataSource);
        List<String> ran = new ArrayList<>();

        assertThrows(IllegalStateException.class, () -> factory.inUnitOfWork(() -> {
            factory.afterCommit(() -> ran.add("action"));
            throw new IllegalStateException("abort the unit");
        }));

        assertEquals(List.of(), ran);
        verify(connection).rollback();
        verify(connection, never()).commit();
    }

    @Test
    void afterCommitActionsOfACallRolledBackToItsSavepointAreDropped() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        connectionWithSavepoints(dataSource);
        AbstractHandleFactory factory = factory(dataSource);
        List<String> ran = new ArrayList<>();

        factory.inUnitOfWork(() -> {
            assertThrows(IllegalStateException.class, () -> factory.withHandle(handle -> {
                factory.afterCommit(() -> ran.add("failed call"));
                throw new IllegalStateException("caught by the work");
            }));
            factory.withHandle(handle -> {
                factory.afterCommit(() -> ran.add("dry run"));
                handle.setRollback(true);
                return null;
            });
            factory.withHandle(handle -> {
                factory.afterCommit(() -> ran.add("committed call"));
                return null;
            });
            return null;
        });

        assertEquals(List.of("committed call"), ran);
    }

    @Test
    void afterCommitActionsOfAnAttemptRolledBackByADeadlockAreDropped() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        connectionWithSavepoints(dataSource);
        AbstractHandleFactory factory = factory(dataSource);
        AtomicInteger attempts = new AtomicInteger();
        List<String> ran = new ArrayList<>();

        factory.inUnitOfWork(() -> {
            int attempt = attempts.incrementAndGet();
            factory.afterCommit(() -> ran.add("attempt " + attempt));
            if (attempt == 1) {
                throw deadlock();
            }
            return null;
        });

        assertEquals(2, attempts.get());
        assertEquals(List.of("attempt 2"), ran);
    }

    @Test
    void failingAfterCommitActionDoesNotFailTheCommittedCall() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = connectionWithSavepoints(dataSource);
        AbstractHandleFactory factory = factory(dataSource);
        List<String> ran = new ArrayList<>();

        String result = factory.inUnitOfWork(() -> {
            factory.afterCommit(() -> {
                throw new IllegalStateException("observer failed");
            });
            factory.afterCommit(() -> ran.add("next action"));
            return "committed";
        });

        assertEquals("committed", result);
        assertEquals(List.of("next action"), ran);
        verify(connection).commit();
    }

    @Test
    void errorCaughtInsideANestedUnitStillRollsBackTheOuterUnit() throws Exception {
        AgroalDataSource dataSource = mock(AgroalDataSource.class);
        Connection connection = connectionWithSavepoints(dataSource);
        AbstractHandleFactory factory = factory(dataSource);
        AssertionError error = new AssertionError("an Error, not an Exception");
        List<String> ran = new ArrayList<>();

        RegistryStorageException thrown = assertThrows(RegistryStorageException.class,
                () -> factory.inUnitOfWork(() -> {
                    factory.afterCommit(() -> ran.add("outer"));
                    // The nested unit is a savepoint-scoped call of the outer unit; the Error must not be
                    // treated like a dry run that only undoes the nested unit.
                    factory.inUnitOfWork(() -> {
                        try {
                            factory.withHandle(handle -> {
                                throw error;
                            });
                        } catch (AssertionError e) {
                            // Caught by the work.
                        }
                        return null;
                    });
                    return "done";
                }));

        assertSame(error, thrown.getCause());
        assertEquals(List.of(), ran);
        verify(connection).rollback();
        verify(connection, never()).commit();
    }
}
