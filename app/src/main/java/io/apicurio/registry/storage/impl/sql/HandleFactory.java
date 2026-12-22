package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.storage.impl.sql.jdb.HandleAction;
import io.apicurio.registry.storage.impl.sql.jdb.HandleCallback;

import java.util.function.Supplier;

public interface HandleFactory {

    /**
     * Execute an operation using a database handle.
     * <p>
     * The outermost call represents a transaction boundary, and the handle factory performs commit or
     * rollback automatically. Auto-commit in JDBC has been turned off.
     * <p>
     * Rollback is performed when an exception is thrown to the outside of this method call.
     * <p>
     * WARNING: This method must not be executed within an existing transaction.
     */
    <R, X extends Exception> R withHandle(HandleCallback<R, X> callback) throws X;

    /**
     * This method extends {@see HandleFactory#withHandle(HandleCallback)} to automatically wrap checked
     * exceptions.
     */
    <R, X extends Exception> R withHandleNoException(HandleCallback<R, X> callback);

    /**
     * This method extends {@see HandleFactory#withHandle(HandleCallback)} to automatically wrap checked
     * exceptions, and is suitable when no value is being returned.
     */
    <X extends Exception> void withHandleNoException(HandleAction<X> callback);

    /**
     * Runs the work as one unit of work: one transaction that every handle call made by the work, on this
     * thread, joins.
     * <ul>
     * <li>Each handle call made directly inside the unit runs under a savepoint (see
     * {@link io.apicurio.registry.storage.impl.sql.jdb.Handle#inSavepoint(HandleCallback)}), so a call that
     * fails, and whose exception the work catches, has its own changes rolled back without rolling back the
     * unit or leaving the transaction aborted. Calls nested deeper keep the usual behaviour.</li>
     * <li>An exception escaping the outermost unit rolls back everything; otherwise everything commits
     * together.</li>
     * <li>A unit inside another unit is one call of the outer unit: it runs under a savepoint, and its own
     * calls run under savepoints too.</li>
     * <li>A deadlock in a call inside the unit rolls back the whole unit, even if the work catches it, and
     * the whole work runs again on a new transaction, like any outermost
     * {@link #withHandle(HandleCallback)} call (a bounded number of times). The work must therefore have no
     * side effects other than its handle calls. If the work catches another failure whose savepoint could
     * not be rolled back to, the unit fails and is not retried.</li>
     * </ul>
     * A unit that opens the transaction runs it at READ COMMITTED (on MySQL, instead of the default
     * REPEATABLE READ), so that after a caught failure such as losing a race to create a row, the work can
     * read the rows committed by the winner.
     * <p>
     * Outside units, handle calls behave as before. The work must stay on the calling thread.
     * <p>
     * On SQL Server, savepoints are not released (the driver does not support it): each call inside the
     * unit adds one, and they all last until the unit ends. A unit making a very large number of calls
     * therefore holds that many savepoints; keep units short.
     * <p>
     * Also on SQL Server, READ COMMITTED reads take shared locks unless the database enables
     * READ_COMMITTED_SNAPSHOT, and a unit holds every lock it takes until it ends. Concurrent units that
     * write the same rows can therefore keep deadlocking for longer than the bounded retry, and a unit can
     * fail with the deadlock. It then fails as a whole, with nothing committed, so the caller can retry it.
     */
    <R> R inUnitOfWork(Supplier<R> work);

    /**
     * Runs the action once the transaction open on this thread commits, or now if no transaction is open
     * (so outside SQL transactions, e.g. on KafkaSQL request threads, nothing changes). The action is
     * dropped if the transaction rolls back, if the savepoint-scoped call or nested unit of work that
     * registered it is rolled back, and if the transaction is retried after a deadlock (the retried work
     * registers it again). Use it for side effects of a write that other threads or systems can observe,
     * such as events and counters. A deferred action that fails is logged; the commit is not undone.
     */
    void afterCommit(Runnable action);

    /**
     * True when a transaction is open on this thread, so storage reads on this thread can see writes that
     * have not been committed yet.
     */
    boolean isInTransaction();

    /**
     * True inside {@link #inUnitOfWork(Supplier)} on this thread.
     */
    boolean isInUnitOfWork();
}
