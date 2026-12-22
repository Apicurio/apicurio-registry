package io.apicurio.registry.storage.impl.sql.jdb;

import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;

public class HandleImpl implements Handle {

    private static final Logger log = LoggerFactory.getLogger(HandleImpl.class);

    @Getter
    private final Connection connection;
    @Getter
    private boolean rollback;
    /**
     * True when a failure inside a savepoint could not be undone on its own: the transaction could not be
     * rolled back to the savepoint, or the failure was a deadlock, after which the database has already
     * rolled back the whole transaction (MySQL, SQL Server) or the work must be retried as a whole. Work that
     * continued after that point is lost, so the outermost call must fail rather than end quietly.
     */
    @Getter
    private boolean savepointLost;
    /**
     * The first failure that made the savepoint lost.
     */
    @Getter
    private Throwable savepointLostCause;
    /**
     * The failure that set the rollback status, when a failed call set it (see
     * {@link #markRollbackOnFailure(Throwable)}); null when nothing did, or when it was set on purpose
     * (a dry run).
     */
    private Throwable rollbackFailure;
    /**
     * Actions to run once the transaction commits, in registration order. Those registered inside a
     * savepoint that is rolled back to are dropped with the savepoint's changes.
     */
    private final List<Runnable> afterCommitActions = new ArrayList<>();

    /**
     * Constructor.
     * 
     * @param connection
     */
    public HandleImpl(Connection connection) {
        this.connection = connection;
    }

    /**
     * @see java.io.Closeable#close()
     */
    @Override
    public void close() throws IOException {
        try {
            this.connection.close();
        } catch (SQLException e) {
            throw new IOException(e);
        }
    }

    /**
     * @see io.apicurio.registry.storage.impl.sql.jdb.Handle#createQuery(java.lang.String)
     */
    @Override
    public Query createQuery(String sql) {
        QueryImpl query = new QueryImpl(connection, sql);
        return query;
    }

    /**
     * @see io.apicurio.registry.storage.impl.sql.jdb.Handle#createUpdate(java.lang.String)
     */
    @Override
    public Update createUpdate(String sql) {
        UpdateImpl update = new UpdateImpl(connection, sql);
        return update;
    }

    @Override
    public void setRollback(boolean rollback) {
        this.rollback = rollback;
        if (!rollback) {
            rollbackFailure = null;
        }
    }

    /**
     * Marks the transaction for rollback because a call made with this handle failed.
     */
    public void markRollbackOnFailure(Throwable failure) {
        rollback = true;
        if (rollbackFailure == null) {
            rollbackFailure = failure;
        }
    }

    /**
     * Registers an action to run once the transaction commits.
     */
    public void afterCommit(Runnable action) {
        afterCommitActions.add(action);
    }

    /**
     * The actions registered with {@link #afterCommit(Runnable)} that are still part of the transaction.
     */
    public List<Runnable> getAfterCommitActions() {
        return List.copyOf(afterCommitActions);
    }

    @Override
    public <R, X extends Exception> R inSavepoint(HandleCallback<R, X> callback) throws X {
        Savepoint savepoint;
        try {
            savepoint = connection.setSavepoint();
        } catch (SQLException e) {
            // Without a savepoint a failure here could not be undone on its own.
            rollback = true;
            throw new RuntimeSqlException(e);
        }
        boolean rollbackBefore = rollback;
        Throwable rollbackFailureBefore = rollbackFailure;
        int afterCommitMark = afterCommitActions.size();
        // Cleared so that a request to roll back made inside the scope (a failed nested call, or a dry
        // run) can be told apart from one made before it.
        rollback = false;
        rollbackFailure = null;
        R result;
        try {
            result = callback.withHandle(this);
        } catch (Exception e) {
            if (rollbackTo(savepoint, e)) {
                dropAfterCommitActions(afterCommitMark);
                restoreRollback(rollbackBefore, rollbackFailureBefore);
            }
            throw e;
        } catch (Error e) {
            // An Error always rolls back the whole transaction, and no enclosing savepoint may clear that.
            markSavepointLost(e);
            throw e;
        }
        if (rollback) {
            if (rollbackFailure != null) {
                // A nested call failed and the callback carried on and returned normally. Its changes
                // are rolled back, but the caller is not told; most likely a bug in the callback.
                log.warn("A call inside a savepoint returned normally after a nested call failed, so its "
                        + "changes have been rolled back.", rollbackFailure);
            }
            // The work asked to be rolled back (e.g. a dry run): undo only this scope.
            rollbackTo(savepoint, null);
            dropAfterCommitActions(afterCommitMark);
            restoreRollback(rollbackBefore, rollbackFailureBefore);
            return result;
        }
        restoreRollback(rollbackBefore, rollbackFailureBefore);
        try {
            connection.releaseSavepoint(savepoint);
        } catch (SQLFeatureNotSupportedException e) {
            // SQL Server does not release savepoints; they end with the transaction.
        } catch (SQLException e) {
            rollback = true;
            throw new RuntimeSqlException(e);
        }
        return result;
    }

    private void restoreRollback(boolean rollbackBefore, Throwable rollbackFailureBefore) {
        rollback = rollbackBefore || savepointLost;
        rollbackFailure = rollbackFailureBefore;
    }

    private void dropAfterCommitActions(int mark) {
        afterCommitActions.subList(mark, afterCommitActions.size()).clear();
    }

    /**
     * Rolls back to the savepoint. On failure the transaction is marked for rollback; the failure is
     * added to the given exception, or thrown when there is none. Returns true when the rollback worked.
     */
    private boolean rollbackTo(Savepoint savepoint, Exception failure) {
        try {
            connection.rollback(savepoint);
            return true;
        } catch (SQLException rollbackFailure) {
            // The transaction is in an unknown state, so it must not be committed.
            markSavepointLost(failure != null ? failure : rollbackFailure);
            if (failure != null) {
                failure.addSuppressed(rollbackFailure);
                return false;
            }
            throw new RuntimeSqlException(rollbackFailure);
        }
    }

    /**
     * Marks the transaction for rollback because a failure inside a savepoint could not be undone on its
     * own. The rollback status can no longer be cleared by a savepoint.
     */
    public void markSavepointLost(Throwable cause) {
        rollback = true;
        savepointLost = true;
        if (savepointLostCause == null) {
            savepointLostCause = cause;
        }
    }
}
