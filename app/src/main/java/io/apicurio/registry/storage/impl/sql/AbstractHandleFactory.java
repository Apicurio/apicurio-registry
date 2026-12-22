package io.apicurio.registry.storage.impl.sql;

import io.agroal.api.AgroalDataSource;
import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.storage.impl.sql.jdb.HandleAction;
import io.apicurio.registry.storage.impl.sql.jdb.HandleCallback;
import io.apicurio.registry.storage.impl.sql.jdb.HandleImpl;
import org.slf4j.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

public abstract class AbstractHandleFactory implements HandleFactory {

    static final int MAX_DEADLOCK_RETRIES = 4;
    private static final long DEADLOCK_RETRY_BASE_DELAY_MS = 10L;
    private static final long DEADLOCK_RETRY_MAX_DELAY_MS = 100L;
    private static final int MYSQL_DEADLOCK_ERROR_CODE = 1213;

    private static final ThreadLocal<Map<String, LocalState>> local = ThreadLocal.withInitial(HashMap::new);

    private AgroalDataSource dataSource;

    private String dataSourceId;

    private Logger log;

    private ConnectionRetryConfig retryConfig;

    protected void initialize(AgroalDataSource dataSource, String dataSourceId, Logger log,
            ConnectionRetryConfig retryConfig) {
        // CDI error if there is no no-args constructor
        this.dataSource = dataSource;
        this.dataSourceId = dataSourceId;
        this.log = log;
        this.retryConfig = retryConfig;
    }

    @Override
    public <R, X extends Exception> R withHandle(HandleCallback<R, X> callback) throws X {
        LocalState state = state();
        if (state.handle != null) {
            // Nested call: join the existing transaction. Never retry here because a database deadlock
            // rolls back the whole transaction and must unwind to the outermost withHandle call.
            return executeWithHandle(state, callback);
        }

        int attempt = 0;
        while (true) {
            try {
                return executeWithHandle(state, callback);
            } catch (Exception e) {
                if (attempt >= MAX_DEADLOCK_RETRIES || !isDeadlock(e)) {
                    @SuppressWarnings("unchecked")
                    X failure = (X) e;
                    throw failure;
                }
                attempt++;
                log.debug("Database deadlock detected (attempt {}/{}), retrying transaction.", attempt,
                        MAX_DEADLOCK_RETRIES, e);
                if (!pauseBeforeDeadlockRetry(attempt)) {
                    @SuppressWarnings("unchecked")
                    X failure = (X) e;
                    throw failure;
                }
            }
        }
    }

    private <R, X extends Exception> R executeWithHandle(LocalState state, HandleCallback<R, X> callback)
            throws X {
        R result = null;
        Throwable callbackFailure = null;
        RuntimeException transactionFailure;
        // True for a call made directly inside a unit of work: it runs under a savepoint, which undoes
        // its changes and keeps the unit's rollback status when it fails.
        boolean savepointScoped = false;
        try {
            // Create a new handle if necessary. Increment the "level" if a handle already exists.
            if (state.handle == null) {
                state.handle = new HandleImpl(openConnection());
                state.level = 0;
            } else {
                state.level++;
                savepointScoped = state.unitLevel >= 0 && state.level == state.unitLevel + 1;
            }

            // Invoke the callback with the handle. This will either return a value (success)
            // or throw some sort of exception.
            result = savepointScoped ? state.handle.inSavepoint(callback) : callback.withHandle(state.handle);
        } catch (SQLException e) {
            markSavepointLostOnDeadlock(state, savepointScoped, e);
            // If a SQL exception is thrown, set the handle to rollback, unless the savepoint already
            // rolled back the call's changes.
            if (state.handle != null && !savepointScoped) {
                state.handle.markRollbackOnFailure(e);
                log.debug("Transaction will rollback.", e);
            }
            // Wrap the SQL exception.
            RegistryStorageException wrapped = new RegistryStorageException(e);
            callbackFailure = wrapped;
        } catch (Exception e) {
            markSavepointLostOnDeadlock(state, savepointScoped, e);
            // If any other exception is thrown, also set the handle to rollback. The callback did not
            // finish, so its work must not be committed (a savepoint-scoped call has been undone already).
            if (state.handle != null && !savepointScoped) {
                state.handle.markRollbackOnFailure(e);
                log.debug("Transaction will rollback.", e);
            }
            callbackFailure = e;
        } catch (Error e) {
            // An Error such as StackOverflowError always rolls back the whole transaction. Marking the
            // savepoint lost keeps an enclosing savepoint-scoped call from clearing the rollback status
            // if the work catches the Error.
            if (state.handle != null) {
                state.handle.markSavepointLost(e);
                log.debug("Transaction will rollback.", e);
            }
            callbackFailure = e;
        } finally {
            transactionFailure = releaseHandle(state, callbackFailure != null);
        }

        if (transactionFailure != null) {
            if (callbackFailure != null) {
                callbackFailure.addSuppressed(transactionFailure);
            } else {
                throw transactionFailure;
            }
        }
        if (callbackFailure instanceof Error error) {
            throw error;
        }
        if (callbackFailure != null) {
            @SuppressWarnings("unchecked")
            X failure = (X) callbackFailure;
            throw failure;
        }
        return result;
    }

    /**
     * A deadlock in a call made directly inside a unit of work cannot be undone by the call's savepoint:
     * MySQL and SQL Server have already rolled back the whole transaction (and SQL Server reports no error
     * when rolling back to the lost savepoint), and on PostgreSQL the unit must be retried as a whole like
     * any deadlocked transaction. The unit is therefore rolled back even if the work catches the exception.
     */
    private static void markSavepointLostOnDeadlock(LocalState state, boolean savepointScoped, Exception e) {
        if (savepointScoped && state.handle != null && isDeadlock(e)) {
            state.handle.markSavepointLost(e);
        }
    }

    /**
     * Returns true if any {@link SQLException} in the cause or JDBC {@code nextException} chain represents
     * a database deadlock or serialization rollback that can safely be retried on a fresh transaction.
     * <p>
     * Matches SQLState {@code 40001} (MySQL error 1213, SQL Server error 1205, H2 40001, PostgreSQL
     * serialization failure), PostgreSQL {@code 40P01} ({@code deadlock_detected}), and MySQL vendor code
     * {@code 1213}. Excludes MySQL lock wait timeouts (error 1205, SQLState {@code 41000}).
     */
    static boolean isDeadlock(Throwable error) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> queue = new ArrayDeque<>();
        if (error != null) {
            queue.add(error);
        }
        while (!queue.isEmpty()) {
            Throwable current = queue.poll();
            if (current == null || !visited.add(current)) {
                continue;
            }
            if (current instanceof SQLException sqlEx) {
                String sqlState = sqlEx.getSQLState();
                if ("40001".equals(sqlState) || "40P01".equals(sqlState)
                        || sqlEx.getErrorCode() == MYSQL_DEADLOCK_ERROR_CODE) {
                    return true;
                }
                if (sqlEx.getNextException() != null) {
                    queue.add(sqlEx.getNextException());
                }
            }
            if (current.getCause() != null) {
                queue.add(current.getCause());
            }
        }
        return false;
    }

    /**
     * Pauses briefly with bounded exponential backoff and jitter before retrying a deadlocked transaction.
     * Package-private so unit tests can override it to avoid sleeping.
     *
     * @return {@code true} if the pause completed, {@code false} if the thread was interrupted
     */
    boolean pauseBeforeDeadlockRetry(int attempt) {
        long backoff = Math.min(DEADLOCK_RETRY_BASE_DELAY_MS << Math.min(attempt - 1, 10),
                DEADLOCK_RETRY_MAX_DELAY_MS);
        long delayMs = backoff + ThreadLocalRandom.current().nextLong(backoff + 1);
        try {
            Thread.sleep(delayMs);
            return true;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Connection openConnection() throws SQLException {
        Connection connection = ConnectionRetryUtil.getConnectionWithRetry(dataSource, retryConfig, log);
        try {
            // We must disable autocommit since we're managing the transactions ourselves.
            connection.setAutoCommit(false);
            return connection;
        } catch (Throwable e) {
            // No handle holds this connection yet, so releaseHandle cannot close it.
            try {
                connection.close();
            } catch (Exception closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    /**
     * @param callbackFailed true when the call is failing anyway, so a rollback caused by a lost savepoint
     *            needs no failure of its own
     */
    private RuntimeException releaseHandle(LocalState state, boolean callbackFailed) {
        if (state.level > 0) {
            log.trace("Exiting nested call (level {}): {} #{}", state.level,
                    state.handle.getConnection(), state.handle.getConnection().hashCode());
            state.level--;
            return null;
        }

        RuntimeException transactionFailure = null;
        List<Runnable> afterCommitActions = List.of();
        try {
            if (state.handle != null) {
                if (state.handle.isRollback()) {
                    log.trace("Rollback: {} #{}", state.handle.getConnection(),
                            state.handle.getConnection().hashCode());
                    state.handle.getConnection().rollback();
                    if (state.handle.isSavepointLost() && !callbackFailed) {
                        // A failure inside a unit of work was caught, but the database could not undo
                        // only that call, so the unit's work has been rolled back: report it.
                        // A deadlock as the cause makes the outermost call retry the whole unit.
                        transactionFailure = new RegistryStorageException(
                                "The transaction was rolled back after a failed statement could not be "
                                        + "undone on its own.",
                                state.handle.getSavepointLostCause());
                    }
                } else {
                    log.trace("Commit: {} #{}", state.handle.getConnection(),
                            state.handle.getConnection().hashCode());
                    state.handle.getConnection().commit();
                    afterCommitActions = state.handle.getAfterCommitActions();
                }
            }
        } catch (Exception e) {
            log.error("Could not release database connection/transaction", e);
            transactionFailure = new RegistryStorageException(
                    "Could not release database connection/transaction.", e);
        } finally {
            // Also runs when commit or rollback throws an Error. A handle left in place would make
            // every later call on this thread join it as a nested call, which never commits.
            closeHandle(state);
        }
        // Run once the handle is closed, so an action that uses storage runs in a transaction of its own.
        runAfterCommitActions(afterCommitActions);
        return transactionFailure;
    }

    private void runAfterCommitActions(List<Runnable> actions) {
        for (Runnable action : actions) {
            try {
                action.run();
            } catch (RuntimeException e) {
                // The transaction has committed, so the caller must not be told it failed.
                log.error("An action to run after a database commit failed.", e);
            }
        }
    }

    private void closeHandle(LocalState state) {
        try {
            if (state.handle != null) {
                state.handle.close();
            }
        } catch (Exception ex) {
            // Nothing we can do
            log.error("Could not close a database connection.", ex);
        } finally {
            state.handle = null;
            state.level = 0;
            state.unitLevel = -1;
        }
    }

    @Override
    public <R, X extends Exception> R withHandleNoException(HandleCallback<R, X> callback) {
        try {
            return withHandle(callback);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RegistryStorageException(e);
        }
    }

    @Override
    public <X extends Exception> void withHandleNoException(HandleAction<X> action) {
        withHandleNoException(handle -> {
            action.withHandle(handle);
            return null;
        });
    }

    @Override
    public <R> R inUnitOfWork(Supplier<R> work) {
        return withHandleNoException(handle -> {
            LocalState state = state();
            if (state.level == 0) {
                // This unit opened the transaction, and no statement has run in it yet.
                useReadCommitted(state.handle.getConnection());
            }
            int enclosingUnitLevel = state.unitLevel;
            state.unitLevel = state.level;
            try {
                return work.get();
            } finally {
                state.unitLevel = enclosingUnitLevel;
            }
        });
    }

    /**
     * Runs the unit's transaction at READ COMMITTED when the connection uses a stricter level (MySQL's
     * default REPEATABLE READ). A unit catches failures and carries on: after losing a race (e.g. a create
     * that fails with ArtifactAlreadyExistsException) it must be able to read the winner's committed rows,
     * which a REPEATABLE READ snapshot taken earlier in the unit hides. PostgreSQL, SQL Server and H2
     * already default to READ COMMITTED. The pool restores the connection's level when it is returned.
     */
    private static void useReadCommitted(Connection connection) throws SQLException {
        if (connection.getTransactionIsolation() > Connection.TRANSACTION_READ_COMMITTED) {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        }
    }

    @Override
    public void afterCommit(Runnable action) {
        LocalState state = state();
        if (state.handle == null) {
            action.run();
        } else {
            state.handle.afterCommit(action);
        }
    }

    @Override
    public boolean isInTransaction() {
        return state().handle != null;
    }

    @Override
    public boolean isInUnitOfWork() {
        return state().unitLevel >= 0;
    }

    private LocalState state() {
        return local.get().computeIfAbsent(dataSourceId, k -> new LocalState());
    }

    private static class LocalState {
        HandleImpl handle;
        int level = 0;
        /** The level of the innermost unit of work, or -1 outside units. */
        int unitLevel = -1;
    }
}
