package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.storage.util.MssqlTestProfile;
import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.enterprise.inject.Typed;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

@QuarkusTest
@Tag(ApicurioTestTags.SLOW)
@TestProfile(MssqlTestProfile.class)
@Typed(SqlWriteTransactionMssqlTest.class)
@DisabledOnOs(OS.MAC)
public class SqlWriteTransactionMssqlTest extends SqlWriteTransactionTest {

    /**
     * The test container, like a default SQL Server database, does not enable READ_COMMITTED_SNAPSHOT.
     */
    @Override
    protected boolean readCommittedTakesSharedLocks() {
        return true;
    }
}
