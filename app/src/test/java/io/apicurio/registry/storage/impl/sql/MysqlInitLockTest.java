package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.storage.impl.sql.jdb.Handle;
import io.apicurio.registry.storage.impl.sql.mappers.DatabaseLockMapper;
import io.apicurio.registry.storage.util.MysqlTestProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * On MySQL the database initialization lock is a session lock (GET_LOCK), so it stays held across commits
 * until RELEASE_LOCK. Two replicas starting against a fresh database must not both run the initialization
 * (issue #11544), and a timed-out GET_LOCK must be reported as a failure rather than treated as acquired.
 * Each "replica" here is a separate thread, so it gets its own connection (handles are per-thread). The
 * commit-before-release ordering itself is covered for every database by AbstractSqlRegistryStorageTest.
 */
@QuarkusTest
@TestProfile(MysqlTestProfile.class)
public class MysqlInitLockTest {

    private static final String LOCK_CALL = "GET_LOCK('" + AbstractSqlRegistryStorage.INIT_LOCK_NAME + "', 30)";

    @Inject
    HandleFactory handles;

    @Inject
    SqlStatements sqlStatements;

    private final ExecutorService otherReplica = Executors.newSingleThreadExecutor();

    @AfterEach
    void stopOtherReplica() {
        otherReplica.shutdownNow();
    }

    @Test
    void secondReplicaCannotTakeTheLockWhileTheFirstHoldsIt() throws Exception {
        CountDownLatch firstHoldsLock = new CountDownLatch(1);
        CountDownLatch secondHasTried = new CountDownLatch(1);

        Future<Integer> first = otherReplica.submit(() -> handles.withHandleNoException(handle -> {
            Integer result = acquire(handle);
            firstHoldsLock.countDown();
            await(secondHasTried);
            release(handle);
            return result;
        }));

        await(firstHoldsLock);
        handles.withHandleNoException(handle -> {
            // A timed-out GET_LOCK must come back negative, so startup fails instead of running unlocked
            Integer result = tryAcquireWithoutWaiting(handle);
            Assertions.assertEquals(-1, result);
            Assertions.assertThrows(RegistryStorageException.class,
                    () -> AbstractSqlRegistryStorage.verifyInitLockAcquired(result));
            return null;
        });
        secondHasTried.countDown();

        Assertions.assertEquals(1, first.get(60, TimeUnit.SECONDS));

        // Once released, the lock can be taken again
        handles.withHandleNoException(handle -> {
            Integer result = tryAcquireWithoutWaiting(handle);
            Assertions.assertEquals(1, result);
            AbstractSqlRegistryStorage.verifyInitLockAcquired(result);
            release(handle);
            return null;
        });
    }

    /**
     * Real-database version of the upgrade-path race from #11544: each upgrade script ends with a plain
     * UPDATE of the schema version, which MySQL (unlike DDL) does not commit implicitly. Replica one takes
     * the lock, updates the version and commits, and is held just before its release, following
     * initializeDatabaseUnderLock()'s order (acquire, schema work, commit, release). Replica two must be
     * waiting on the lock at that point (MySQL shows its connection in the "User lock" state), and once
     * replica one releases it, replica two must read the committed version.
     */
    @Test
    void secondReplicaReadsTheCommittedVersionOnceItGetsTheLock() throws Exception {
        handles.withHandleNoException(handle -> {
            handle.createUpdate("DROP TABLE IF EXISTS init_lock_race_version").execute();
            handle.createUpdate("CREATE TABLE init_lock_race_version (id INT PRIMARY KEY, version INT)").execute();
            handle.createUpdate("INSERT INTO init_lock_race_version (id, version) VALUES (1, 1)").execute();
            return null;
        });

        CountDownLatch firstCommitted = new CountDownLatch(1);
        CountDownLatch firstMayRelease = new CountDownLatch(1);
        CountDownLatch secondConnected = new CountDownLatch(1);
        AtomicInteger secondConnectionId = new AtomicInteger(-1);
        ExecutorService replicas = Executors.newFixedThreadPool(2);
        try {
            Future<Object> first = replicas.submit(() -> handles.withHandleNoException(handle -> {
                AbstractSqlRegistryStorage.verifyInitLockAcquired(acquire(handle));
                handle.createUpdate("UPDATE init_lock_race_version SET version = 2 WHERE id = 1").execute();
                handle.commit();
                firstCommitted.countDown();
                await(firstMayRelease);
                release(handle);
                return null;
            }));
            await(firstCommitted);

            Future<Integer> second = replicas.submit(() -> handles.withHandleNoException(handle -> {
                secondConnectionId.set(handle.createQuery("SELECT CAST(CONNECTION_ID() AS SIGNED)")
                        .mapTo(Integer.class).one());
                secondConnected.countDown();
                AbstractSqlRegistryStorage.verifyInitLockAcquired(acquire(handle));
                Integer version = handle.createQuery("SELECT version FROM init_lock_race_version WHERE id = 1")
                        .mapTo(Integer.class).one();
                release(handle);
                return version;
            }));
            await(secondConnected);

            // A plain timeout below would also pass if replica two were merely slow, so first confirm that
            // its connection is waiting in GET_LOCK.
            Assertions.assertTrue(waitingOnUserLock(secondConnectionId.get()),
                    "expected replica two to be waiting on the init lock while replica one still holds it");
            Assertions.assertThrows(TimeoutException.class, () -> second.get(500, TimeUnit.MILLISECONDS),
                    "expected replica two to stay blocked until replica one releases the lock");

            firstMayRelease.countDown();
            first.get(60, TimeUnit.SECONDS);
            Assertions.assertEquals(2, second.get(60, TimeUnit.SECONDS),
                    "replica two must read the version replica one committed before releasing the lock");
        } finally {
            firstMayRelease.countDown();
            replicas.shutdownNow();
            handles.withHandleNoException(handle -> {
                handle.createUpdate("DROP TABLE IF EXISTS init_lock_race_version").execute();
                return null;
            });
        }
    }

    /**
     * Polls the process list until the given connection is waiting in GET_LOCK, which MySQL reports as the
     * "User lock" state, for up to 5 seconds. The test user can see its own connections there without the
     * PROCESS privilege.
     */
      private boolean waitingOnUserLock(int connectionId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Integer waiting = handles.withHandleNoException(handle -> {
                return handle.createQuery("SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE ID = "
                        + connectionId + " AND STATE = 'User lock'").mapTo(Integer.class).one();
            });
            if (waiting != null && waiting > 0) {
                return true;
            }
            Thread.sleep(20);
        }
        return false;
    }

    private Integer acquire(Handle handle) {
        return handle.createQuery(sqlStatements.acquireInitLock()).map(DatabaseLockMapper.instance).one();
    }

    /**
     * The real statement waits up to 30 seconds; use the same statement with a zero timeout so a test does
     * not have to wait for the timeout.
     */
    private Integer tryAcquireWithoutWaiting(Handle handle) {
        String statement = sqlStatements.acquireInitLock();
        Assertions.assertTrue(statement.contains(LOCK_CALL), statement);
        String noWait = statement.replace(LOCK_CALL,
                "GET_LOCK('" + AbstractSqlRegistryStorage.INIT_LOCK_NAME + "', 0)");
        return handle.createQuery(noWait).map(DatabaseLockMapper.instance).one();
    }

    private void release(Handle handle) {
        handle.createQuery(sqlStatements.releaseInitLock()).map(DatabaseLockMapper.instance).one();
    }

    private static void await(CountDownLatch latch) {
        try {
            Assertions.assertTrue(latch.await(60, TimeUnit.SECONDS), "Timed out waiting for the other replica");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
