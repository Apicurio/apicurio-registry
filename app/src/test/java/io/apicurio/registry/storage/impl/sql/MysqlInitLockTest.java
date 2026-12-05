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

    private static final String LOCK_CALL = "GET_LOCK('apicurio_init_lock', 30)";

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
        String noWait = statement.replace(LOCK_CALL, "GET_LOCK('apicurio_init_lock', 0)");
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
