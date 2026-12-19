package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.storage.error.RegistryStorageException;
import io.apicurio.registry.storage.impl.sql.jdb.Handle;
import io.apicurio.registry.storage.impl.sql.jdb.MappedQuery;
import io.apicurio.registry.storage.impl.sql.jdb.Query;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class AbstractSqlRegistryStorageTest {

    @Test
    void testIsDatabaseCurrentRawThrowsWhenSchemaIsNewer() {
        TestSqlRegistryStorage storage = new TestSqlRegistryStorage();
        storage.log = LoggerFactory.getLogger(AbstractSqlRegistryStorageTest.class);
        int newerVersion = AbstractSqlRegistryStorage.getDbVersion() + 1;
        storage.mockVersion = newerVersion;

        RuntimeException ex = Assertions.assertThrows(RuntimeException.class, () -> {
            storage.isDatabaseCurrentRaw(null);
        });

        Assertions.assertTrue(ex.getMessage().contains(String.valueOf(newerVersion)));
        Assertions.assertTrue(ex.getMessage().contains(String.valueOf(AbstractSqlRegistryStorage.getDbVersion())));
        Assertions.assertTrue(ex.getMessage().contains("Starting an older version of the registry against a newer database schema is not supported"));
    }

    @Test
    void testIsDatabaseCurrentRawReturnsTrueWhenCurrent() {
        TestSqlRegistryStorage storage = new TestSqlRegistryStorage();
        storage.log = LoggerFactory.getLogger(AbstractSqlRegistryStorageTest.class);
        storage.mockVersion = AbstractSqlRegistryStorage.getDbVersion();

        Assertions.assertTrue(storage.isDatabaseCurrentRaw(null));
    }

    @Test
    void testIsDatabaseCurrentRawReturnsFalseWhenOlder() {
        TestSqlRegistryStorage storage = new TestSqlRegistryStorage();
        storage.log = LoggerFactory.getLogger(AbstractSqlRegistryStorageTest.class);
        storage.mockVersion = 100;

        Assertions.assertFalse(storage.isDatabaseCurrentRaw(null));
    }

    @Test
    void testIsDatabaseCurrentRawThrowsWhenLegacyV2() {
        TestSqlRegistryStorage storage = new TestSqlRegistryStorage();
        storage.log = LoggerFactory.getLogger(AbstractSqlRegistryStorageTest.class);
        storage.mockVersion = 99;

        RuntimeException ex = Assertions.assertThrows(RuntimeException.class, () -> {
            storage.isDatabaseCurrentRaw(null);
        });
        Assertions.assertTrue(ex.getMessage().contains("Detected legacy 2.x database"));
    }

    @Test
    void testUpgradeDatabaseRawThrowsWhenFromVersionIsNewer() {
        TestSqlRegistryStorage storage = new TestSqlRegistryStorage();
        storage.log = LoggerFactory.getLogger(AbstractSqlRegistryStorageTest.class);
        int newerVersion = AbstractSqlRegistryStorage.getDbVersion() + 1;
        storage.mockVersion = newerVersion;

        RuntimeException ex = Assertions.assertThrows(RuntimeException.class, () -> {
            storage.upgradeDatabaseRaw(null);
        });

        Assertions.assertTrue(ex.getMessage().contains(String.valueOf(newerVersion)));
        Assertions.assertTrue(ex.getMessage().contains(String.valueOf(AbstractSqlRegistryStorage.getDbVersion())));
        Assertions.assertTrue(ex.getMessage().contains("Starting an older version of the registry against a newer database schema is not supported"));
    }

    @Test
    void testVerifyInitLockAcquiredAcceptsSuccessResult() {
        // sp_getapplock returns 0 (granted immediately) or 1 (granted after waiting); other dialects return 1
        Assertions.assertDoesNotThrow(() -> AbstractSqlRegistryStorage.verifyInitLockAcquired(0));
        Assertions.assertDoesNotThrow(() -> AbstractSqlRegistryStorage.verifyInitLockAcquired(1));
    }

    @Test
    void testVerifyInitLockAcquiredRejectsFailedLock() {
        // Timeout (-1) and error (-999), as returned by sp_getapplock and the normalized MySQL query
        for (Integer result : new Integer[] { -1, -999, null }) {
            RegistryStorageException ex = Assertions.assertThrows(RegistryStorageException.class,
                    () -> AbstractSqlRegistryStorage.verifyInitLockAcquired(result));
            Assertions.assertTrue(ex.getMessage().contains("initialization lock"));
        }
    }

    @Test
    void testFreshDatabaseIsCommittedBeforeTheInitLockIsReleased() throws Exception {
        LockOrderStorage storage = new LockOrderStorage(false, AbstractSqlRegistryStorage.getDbVersion());

        storage.initializeDatabaseUnderLock(storage.handle);

        Assertions.assertEquals(List.of("acquire", "initialize", "commit", "release"), storage.calls);
    }

    @Test
    void testUpgradeIsCommittedBeforeTheInitLockIsReleased() throws Exception {
        LockOrderStorage storage = new LockOrderStorage(true, AbstractSqlRegistryStorage.getDbVersion() - 1);

        storage.initializeDatabaseUnderLock(storage.handle);

        Assertions.assertEquals(List.of("acquire", "upgrade", "commit", "release"), storage.calls);
    }

    @Test
    void testFailedInitializationIsRolledBackBeforeTheInitLockIsReleased() throws Exception {
        LockOrderStorage storage = new LockOrderStorage(false, AbstractSqlRegistryStorage.getDbVersion());
        storage.failInitialization = true;

        IllegalStateException ex = Assertions.assertThrows(IllegalStateException.class,
                () -> storage.initializeDatabaseUnderLock(storage.handle));

        Assertions.assertEquals("initialization failed", ex.getMessage());
        Assertions.assertEquals(List.of("acquire", "initialize", "rollback", "release"), storage.calls);
    }

    @Test
    void testNothingRunsWhenTheInitLockIsNotAcquired() throws Exception {
        LockOrderStorage storage = new LockOrderStorage(false, AbstractSqlRegistryStorage.getDbVersion());
        storage.lockResult = -1;

        Assertions.assertThrows(RegistryStorageException.class,
                () -> storage.initializeDatabaseUnderLock(storage.handle));

        // No schema work, and no release of a lock that was never held
        Assertions.assertEquals(List.of("acquire"), storage.calls);
    }

    private static class TestSqlRegistryStorage extends AbstractSqlRegistryStorage {
        int mockVersion;

        @Override
        public void initialize() {
            // No-op: this test stub requires no initialization.
        }

        @Override
        protected int getDatabaseVersionRaw(Handle handle) {
            return mockVersion;
        }
    }

    /**
     * Records, in order, the lock queries, the schema work and the commit/rollback calls that
     * initializeDatabaseUnderLock() makes, so the tests can check that the schema work is committed (or
     * rolled back) before the lock is released on both the initialization and the upgrade path.
     */
    private static class LockOrderStorage extends AbstractSqlRegistryStorage {
        final List<String> calls = new ArrayList<>();
        final Handle handle = mock(Handle.class);
        final boolean initialized;
        final int version;
        boolean failInitialization;
        int lockResult = 1;

        @SuppressWarnings("unchecked")
        LockOrderStorage(boolean initialized, int version) throws SQLException {
            this.initialized = initialized;
            this.version = version;
            this.log = LoggerFactory.getLogger(AbstractSqlRegistryStorageTest.class);
            this.sqlStatements = mock(SqlStatements.class);
            when(sqlStatements.acquireInitLock()).thenReturn("ACQUIRE");
            when(sqlStatements.releaseInitLock()).thenReturn("RELEASE");

            MappedQuery<Integer> lockQueryResult = mock(MappedQuery.class);
            when(lockQueryResult.one()).thenAnswer(invocation -> lockResult);
            Query lockQuery = mock(Query.class);
            doReturn(lockQueryResult).when(lockQuery).map(any());
            when(handle.createQuery(anyString())).thenAnswer(invocation -> {
                calls.add("ACQUIRE".equals(invocation.getArgument(0)) ? "acquire" : "release");
                return lockQuery;
            });
            doAnswer(invocation -> calls.add("commit")).when(handle).commit();
            doAnswer(invocation -> calls.add("rollback")).when(handle).rollback();
        }

        @Override
        public void initialize() {
            // No-op: this test stub requires no initialization.
        }

        @Override
        protected boolean isDatabaseInitializedRaw(Handle handle) {
            return initialized;
        }

        @Override
        protected void initializeDatabaseRaw(Handle handle) {
            calls.add("initialize");
            if (failInitialization) {
                throw new IllegalStateException("initialization failed");
            }
        }

        @Override
        protected int getDatabaseVersionRaw(Handle handle) {
            return version;
        }

        @Override
        protected void upgradeDatabaseRaw(Handle handle) {
            calls.add("upgrade");
        }
    }
}
