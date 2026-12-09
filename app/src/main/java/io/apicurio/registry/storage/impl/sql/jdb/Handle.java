package io.apicurio.registry.storage.impl.sql.jdb;

import java.io.Closeable;
import java.sql.SQLException;

public interface Handle extends Closeable {

    /**
     * Create a new Query from the given SQL.
     * 
     * @param sql
     */
    Query createQuery(String sql);

    /**
     * Create a new Update statement from the given SQL.
     * 
     * @param sql
     */
    Update createUpdate(String sql);

    /**
     * Set the rollback status of this handle. If set to true, the database transaction will be rolled back
     * instead of commited.
     * 
     * @param rollback
     */
    void setRollback(boolean rollback);

    /**
     * Commits the current database transaction immediately, without waiting for the handle to be released.
     * Used by database initialization to make the schema work durable before the session-scoped
     * initialization lock is released on the same connection.
     * <p>
     * The handle factory still commits or rolls back when the outermost callback exits, and a new
     * transaction starts with the next statement on the handle. So once this has run, a later rollback,
     * whether called explicitly or issued by the handle factory after an exception, only undoes work done
     * after this commit, not everything since the callback started. That only matters when statements
     * still run on the handle after this call (for database initialization, the lock release). If this
     * call is ever the last statement on the handle, the exit-time commit or rollback has nothing left to
     * act on, but that should be checked rather than assumed.
     */
    void commit() throws SQLException;

    /**
     * Rolls back the current database transaction immediately, without waiting for the handle to be
     * released. Used by database initialization when the schema work fails: on PostgreSQL a failed
     * statement aborts the transaction and every later statement except a rollback fails with "current
     * transaction is aborted", so the rollback has to run before the lock is released rather than be
     * deferred to the handle factory with {@link #setRollback(boolean)}.
     */
    void rollback() throws SQLException;
}
