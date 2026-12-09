package io.apicurio.registry.storage.impl.sql;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Real-database race test for the SQL Server init lock (a session-owned sp_getapplock on
 * {@link AbstractSqlRegistryStorage#INIT_LOCK_NAME}), against SQL Server in Testcontainers. See
 * {@link AbstractInitLockRaceTest} for the scenario.
 * <p>
 * Only the shipped commit-then-release order is tested here. With the old release-then-commit order, SQL
 * Server's catalog read in replica two blocks on replica one's uncommitted CREATE TABLE instead of returning
 * a wrong answer, so that order has no clean failure to assert on this database.
 */
class SqlServerInitLockRaceTest extends AbstractInitLockRaceTest {

    private static MSSQLServerContainer container;

    @BeforeAll
    static void startSqlServer() {
        container = new MSSQLServerContainer(
                DockerImageName.parse("mcr.microsoft.com/mssql/server").withTag("2022-latest"))
                .acceptLicense();
        container.start();
    }

    @AfterAll
    static void stopSqlServer() {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    void commitBeforeReleaseKeepsTheSecondReplicaOutUntilTheSchemaIsCommitted() throws Exception {
        assertCommitBeforeReleaseKeepsTheSecondReplicaOut("race_commit_first");
    }

    @Override
    protected Connection connect() throws SQLException {
        return container.createConnection("");
    }

    @Override
    protected SqlStatements statements() {
        return new SQLServerSqlStatements();
    }

    @Override
    protected int sessionId(Connection connection) throws SQLException {
        try (Statement stmt = connection.createStatement(); ResultSet rs = stmt.executeQuery("SELECT @@SPID")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Override
    protected boolean isWaitingOnInitLock(Connection observer, int sessionId) throws SQLException {
        try (PreparedStatement stmt = observer.prepareStatement("SELECT 1 FROM sys.dm_tran_locks "
                + "WHERE request_session_id = ? AND resource_type = 'APPLICATION' AND request_status = 'WAIT'")) {
            stmt.setInt(1, sessionId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }
}
