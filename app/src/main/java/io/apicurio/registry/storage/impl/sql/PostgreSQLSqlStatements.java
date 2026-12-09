package io.apicurio.registry.storage.impl.sql;

/**
 * PostgreSQL implementation of the sql statements interface. Provides sql statements that are specific to
 * PostgreSQL, where applicable.
 */
public class PostgreSQLSqlStatements extends CommonSqlStatements {

    @Override
    public String insertContentIfAbsent() {
        return insertContent() + " ON CONFLICT (contentHash) DO NOTHING";
    }

    /**
     * Constructor.
     */
    public PostgreSQLSqlStatements() {
    }

    /**
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#dbType()
     */
    @Override
    public String dbType() {
        return "postgresql";
    }

    /**
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#isPrimaryKeyViolation(java.lang.Exception)
     */
    @Override
    public boolean isPrimaryKeyViolation(Exception error) {
        return error.getMessage().contains("violates unique constraint");
    }

    /**
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#isForeignKeyViolation(java.lang.Exception)
     */
    @Override
    public boolean isForeignKeyViolation(Exception error) {
        return error.getMessage().contains("violates foreign key constraint");
    }

    @Override
    public String upsertBranch() {
        return """
                INSERT INTO branches (groupId, artifactId, branchId, description, systemDefined, owner, createdOn, modifiedBy, modifiedOn)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (groupId, artifactId, branchId) DO NOTHING
                """;
    }

    @Override
    public String upsertConfigProperty() {
        return "INSERT INTO config (propName, propValue, modifiedOn) VALUES (?, ?, ?) "
                + "ON CONFLICT (propName) DO UPDATE SET propValue = EXCLUDED.propValue, modifiedOn = EXCLUDED.modifiedOn";
    }

    @Override
    public String createDataSnapshot() {
        throw new IllegalStateException("Snapshot creation is not supported for Postgresql storage");
    }

    @Override
    public String restoreFromSnapshot() {
        throw new IllegalStateException("Restoring from snapshot is not supported for Postgresql storage");
    }

    @Override
    public String createOutboxEvent() {
        return """
                INSERT INTO outbox (id, aggregatetype, aggregateid, type, payload)
                VALUES (?, ?, ?, ?, ?::jsonb)
                """;
    }

    /**
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#acquireInitLock()
     */
    @Override
    public String acquireInitLock() {
        // Session-level advisory lock on AbstractSqlRegistryStorage.INIT_LOCK_KEY, session-scoped like
        // MySQL's GET_LOCK and SQL Server's session-owned sp_getapplock. It blocks until acquired and stays
        // held across commits until releaseInitLock(); the caller commits the schema work before releasing
        // it. Older registry versions take the same session lock on the same key, so old and new replicas
        // still exclude each other during a rolling upgrade.
        // Note: pg_advisory_lock() returns void, so select 1 from it to get a positive result
        return "SELECT 1 FROM pg_advisory_lock(" + AbstractSqlRegistryStorage.INIT_LOCK_KEY + ")";
    }

    /**
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#releaseInitLock()
     */
    @Override
    public String releaseInitLock() {
        // Called after the initialization transaction has committed (or rolled back).
        // Note: pg_advisory_unlock() returns boolean, where true = successfully unlocked
        return "SELECT CASE WHEN pg_advisory_unlock(" + AbstractSqlRegistryStorage.INIT_LOCK_KEY
                + ") THEN 1 ELSE 0 END";
    }


    /**
     * Uses the native PostgreSQL sequence.
     *
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#nextSequenceValue(String)
     */
    @Override
    public String nextSequenceValue(String sequenceName) {
        return "SELECT nextval('" + nativeSequenceName(sequenceName) + "')";
    }

    /**
     * Reads the last issued value, or 0 if none.
     *
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#selectSequenceLastValue(String)
     */
    @Override
    public String selectSequenceLastValue(String sequenceName) {
        return "SELECT CASE WHEN is_called THEN last_value ELSE 0 END FROM "
                + nativeSequenceName(sequenceName);
    }

    /**
     * Sets the sequence to the bound value. setval is absolute, so GREATEST keeps it from rewinding
     * past values already issued when the statement runs.
     *
     * @see io.apicurio.registry.storage.impl.sql.SqlStatements#advanceSequenceValue(String)
     */
    @Override
    public String advanceSequenceValue(String sequenceName) {
        String name = nativeSequenceName(sequenceName);
        return "SELECT setval('" + name + "', GREATEST(?, (SELECT last_value FROM " + name + ")), true)";
    }

}
