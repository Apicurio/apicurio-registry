package io.apicurio.registry.storage.impl.sql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real-database race tests for the database initialization lock, shared by the PostgreSQL and SQL Server
 * tests (adapted from the race tests in #11517).
 * <p>
 * {@link AbstractSqlRegistryStorage#initializeDatabaseUnderLock} acquires the session-scoped init lock,
 * creates or upgrades the schema, commits, and only then releases the lock. These tests replay that sequence
 * over two real connections ("replicas"), using the exact lock statements each dialect ships, and hold
 * replica one at a chosen point under explicit {@link CountDownLatch} control instead of racing against the
 * clock. Whether replica two is really blocked on the lock (and not just slow to get there) is confirmed
 * through the database's own lock introspection.
 * <p>
 * The call-order unit tests in {@link AbstractSqlRegistryStorageTest} check that initializeDatabaseUnderLock()
 * itself keeps the commit-then-release order; these check that this order, with the real lock, actually keeps
 * a second replica out until the schema is committed. The two are complementary.
 */
abstract class AbstractInitLockRaceTest {

    private static final long TIMEOUT_SECONDS = 10;

    /**
     * @return a new connection to the test database
     */
    protected abstract Connection connect() throws SQLException;

    /**
     * @return the dialect's shipped SQL statements, whose acquireInitLock() and releaseInitLock() are used as is
     */
    protected abstract SqlStatements statements();

    /**
     * @return the server-side id of the connection's session (for example pg_backend_pid() or @@SPID)
     */
    protected abstract int sessionId(Connection connection) throws SQLException;

    /**
     * Checks, from a separate observer connection, whether the given session is currently waiting on an
     * ungranted init lock.
     */
    protected abstract boolean isWaitingOnInitLock(Connection observer, int sessionId) throws SQLException;

    /**
     * The shipped order: replica one creates the schema and commits, and is held just before it releases the
     * lock. Replica two must be waiting on the lock at that point, and once replica one releases it, replica
     * two must see the committed table.
     */
    protected void assertCommitBeforeReleaseKeepsTheSecondReplicaOut(String table) throws Exception {
        CountDownLatch firstCommitted = new CountDownLatch(1);
        CountDownLatch firstMayRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> firstCreated = pool.submit(() -> {
                try (Connection conn = connect()) {
                    conn.setAutoCommit(false);
                    boolean created;
                    try (Statement stmt = conn.createStatement()) {
                        acquire(stmt);
                        created = !tableExists(conn, table);
                        if (created) {
                            stmt.execute("CREATE TABLE " + table + " (id INT PRIMARY KEY)");
                        }
                        conn.commit();
                        firstCommitted.countDown();
                        awaitOrFail(firstMayRelease, "replica one was never told it may release the lock");
                        stmt.execute(statements().releaseInitLock());
                    }
                    conn.commit();
                    return created;
                }
            });
            assertTrue(firstCommitted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "replica one did not commit in time");

            AtomicInteger secondSession = new AtomicInteger(-1);
            CountDownLatch secondConnected = new CountDownLatch(1);
            Future<Boolean> secondSawTable = pool
                    .submit(() -> runSecondReplica(table, secondSession, secondConnected));
            assertTrue(secondConnected.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "replica two did not connect in time");

            // A plain timeout below would also pass if replica two were merely slow, so first confirm that
            // its session is waiting on the init lock.
            assertTrue(waitUntilWaitingOnInitLock(secondSession.get()),
                    "expected replica two to be waiting on the init lock while replica one still holds it");
            assertThrows(TimeoutException.class, () -> secondSawTable.get(500, TimeUnit.MILLISECONDS),
                    "expected replica two to stay blocked until replica one releases the lock");

            firstMayRelease.countDown();
            assertTrue(firstCreated.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "replica one must have created the table");
            assertTrue(secondSawTable.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "replica two must see the committed table once it gets the lock");
        } finally {
            firstMayRelease.countDown();
            pool.shutdownNow();
        }
    }

    /**
     * The old order, kept to show why the commit has to come first: replica one creates the schema and
     * releases the lock, and is held just before its commit. Replica two then gets the lock straight away and
     * sees no table, so it would initialize the database a second time. Only usable on databases where reading
     * the catalog does not block on another session's uncommitted DDL (PostgreSQL, not SQL Server).
     */
    protected void assertReleaseBeforeCommitLetsTheSecondReplicaIn(String table) throws Exception {
        CountDownLatch firstReleased = new CountDownLatch(1);
        CountDownLatch firstMayCommit = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> firstCreated = pool.submit(() -> {
                try (Connection conn = connect()) {
                    conn.setAutoCommit(false);
                    boolean created;
                    try (Statement stmt = conn.createStatement()) {
                        acquire(stmt);
                        created = !tableExists(conn, table);
                        if (created) {
                            stmt.execute("CREATE TABLE " + table + " (id INT PRIMARY KEY)");
                        }
                        stmt.execute(statements().releaseInitLock());
                    }
                    firstReleased.countDown();
                    awaitOrFail(firstMayCommit, "replica one was never told it may commit");
                    conn.commit();
                    return created;
                }
            });
            assertTrue(firstReleased.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "replica one did not release the lock in time");

            Future<Boolean> secondSawTable = pool
                    .submit(() -> runSecondReplica(table, new AtomicInteger(), new CountDownLatch(1)));
            assertFalse(secondSawTable.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "expected replica two to get the lock and see no table before replica one's commit");

            firstMayCommit.countDown();
            assertTrue(firstCreated.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "replica one must have created the table");
        } finally {
            firstMayCommit.countDown();
            pool.shutdownNow();
        }
    }

    /**
     * Replica two: acquire the lock, check whether the table exists, release, commit.
     *
     * @return whether replica two saw the table once it held the lock
     */
    private boolean runSecondReplica(String table, AtomicInteger session, CountDownLatch connected)
            throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            session.set(sessionId(conn));
            connected.countDown();
            boolean exists;
            try (Statement stmt = conn.createStatement()) {
                acquire(stmt);
                exists = tableExists(conn, table);
                stmt.execute(statements().releaseInitLock());
            }
            conn.commit();
            return exists;
        }
    }

    /**
     * Runs the dialect's acquireInitLock() and checks its result the same way initializeDatabaseUnderLock()
     * does. Lock failures (such as sp_getapplock's negative codes) come back as an ordinary result, not an
     * exception, so the result has to be read. Walks every result of the batch, since SQL Server's statement
     * is a DECLARE/EXEC/SELECT batch.
     */
    private void acquire(Statement stmt) throws SQLException {
        Integer result = null;
        boolean isResultSet = stmt.execute(statements().acquireInitLock());
        while (true) {
            if (isResultSet) {
                try (ResultSet rs = stmt.getResultSet()) {
                    if (rs.next()) {
                        result = rs.getInt(1);
                    }
                }
            } else if (stmt.getUpdateCount() == -1) {
                break;
            }
            isResultSet = stmt.getMoreResults();
        }
        AbstractSqlRegistryStorage.verifyInitLockAcquired(result);
    }

    private boolean waitUntilWaitingOnInitLock(int sessionId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try (Connection observer = connect()) {
            while (System.nanoTime() < deadline) {
                if (isWaitingOnInitLock(observer, sessionId)) {
                    return true;
                }
                Thread.sleep(20);
            }
            return false;
        }
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        try (PreparedStatement stmt = conn
                .prepareStatement("SELECT 1 FROM information_schema.tables WHERE table_name = ?")) {
            stmt.setString(1, table);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void awaitOrFail(CountDownLatch latch, String message) throws InterruptedException {
        // Fails loudly instead of carrying on, so a coordination failure in the test cannot silently shrink
        // the controlled window the assertions depend on.
        if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            throw new AssertionError(message);
        }
    }
}
