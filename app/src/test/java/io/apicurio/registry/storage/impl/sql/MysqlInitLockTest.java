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

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * On MySQL the database initialization lock is a session lock (GET_LOCK), so it stays held across commits
 * until RELEASE_LOCK. Two replicas starting against a fresh database must not both run the initialization,
 * and whatever the first replica wrote under the lock must be committed before the second one acquires it
 * (issue #11544). Each "replica" here is a separate thread, so it gets its own connection (handles are
 * per-thread).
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

    @Test
    void nextLockHolderSeesWhatThePreviousHolderWrote() throws Exception {
        String propName = "init-lock-test-" + UUID.randomUUID();
        CountDownLatch firstHoldsLock = new CountDownLatch(1);

        // First replica: takes the lock, writes a row (as the initialization does when it records the schema
        // version), then commits before releasing the lock, which is the order PR #11431 enforces
        Future<?> first = otherReplica.submit(() -> handles.withHandleNoException(handle -> {
            Assertions.assertEquals(1, acquire(handle));
            handle.createUpdate("INSERT INTO apicurio (propName, propValue) VALUES (?, 'written-under-lock')")
                    .bind(0, propName).execute();
            firstHoldsLock.countDown();
            // Give the second replica time to start waiting on the lock
            Thread.sleep(1000);
            handle.commit();
            release(handle);
            return null;
        }));

        await(firstHoldsLock);
        try {
            // Second replica: blocks on the lock, then must see the committed row as soon as it gets the lock.
            // If the lock were released before the commit, this read could run first and find nothing.
            handles.withHandleNoException(handle -> {
                Assertions.assertEquals(1, acquire(handle));
                try {
                    List<String> values = handle
                            .createQuery("SELECT propValue FROM apicurio WHERE propName = ?")
                            .bind(0, propName).mapTo(String.class).list();
                    Assertions.assertEquals(List.of("written-under-lock"), values);
                } finally {
                    release(handle);
                }
                return null;
            });
            first.get(60, TimeUnit.SECONDS);
        } finally {
            handles.withHandleNoException(handle -> {
                handle.createUpdate("DELETE FROM apicurio WHERE propName = ?").bind(0, propName).execute();
                return null;
            });
        }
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
