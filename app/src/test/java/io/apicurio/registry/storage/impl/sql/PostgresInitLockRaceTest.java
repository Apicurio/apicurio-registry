package io.apicurio.registry.storage.impl.sql;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Real-database race test for the PostgreSQL init lock (a session-level advisory lock on
 * {@link AbstractSqlRegistryStorage#INIT_LOCK_KEY}), against an embedded PostgreSQL. See
 * {@link AbstractInitLockRaceTest} for the scenarios.
 */
class PostgresInitLockRaceTest extends AbstractInitLockRaceTest {

    private static EmbeddedPostgres postgres;

    @BeforeAll
    static void startPostgres() throws IOException {
        postgres = EmbeddedPostgres.start();
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    @Test
    void commitBeforeReleaseKeepsTheSecondReplicaOutUntilTheSchemaIsCommitted() throws Exception {
        assertCommitBeforeReleaseKeepsTheSecondReplicaOut("race_commit_first");
    }

    @Test
    void releaseBeforeCommitLetsTheSecondReplicaSeeAnUninitializedDatabase() throws Exception {
        assertReleaseBeforeCommitLetsTheSecondReplicaIn("race_release_first");
    }

    @Override
    protected Connection connect() throws SQLException {
        return postgres.getPostgresDatabase().getConnection();
    }

    @Override
    protected SqlStatements statements() {
        return new PostgreSQLSqlStatements();
    }

    @Override
    protected int sessionId(Connection connection) throws SQLException {
        try (Statement stmt = connection.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT pg_backend_pid()")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Override
    protected boolean isWaitingOnInitLock(Connection observer, int sessionId) throws SQLException {
        // A single bigint advisory key below 2^32 shows up in pg_locks as objid = key (classid = 0).
        try (PreparedStatement stmt = observer.prepareStatement("SELECT 1 FROM pg_locks WHERE pid = ? "
                + "AND locktype = 'advisory' AND objid::bigint = ? AND NOT granted")) {
            stmt.setInt(1, sessionId);
            stmt.setLong(2, AbstractSqlRegistryStorage.INIT_LOCK_KEY);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }
}
