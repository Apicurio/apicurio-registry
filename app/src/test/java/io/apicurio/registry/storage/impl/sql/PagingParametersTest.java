package io.apicurio.registry.storage.impl.sql;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Pagination with {@code limit=0} is a valid request (empty page, total count still returned). SQL Server
 * rejects {@code FETCH NEXT 0 ROWS}, so its bound paging values must never ask for a zero-row fetch.
 */
class PagingParametersTest {

    @Test
    void testSqlServerPagingClauseTakesOffsetThenFetchCount() {
        String sql = new SQLServerSqlStatements().selectTableTemplate("*", "groups", "g", "", "ORDER BY g.groupId");
        Assertions.assertTrue(sql.endsWith("OFFSET ? ROWS FETCH NEXT ? ROWS ONLY"), sql);
    }

    @Test
    void testSqlServerPositiveLimitIsPassedThrough() {
        Assertions.assertArrayEquals(new int[] { 20, 10 }, new SQLServerSqlStatements().pagingParameters(20, 10));
    }

    @Test
    void testSqlServerZeroLimitNeverFetchesZeroRows() {
        // An empty page is a one-row fetch starting past the last possible row: FETCH NEXT must be > 0.
        Assertions.assertArrayEquals(new int[] { Integer.MAX_VALUE, 1 },
                new SQLServerSqlStatements().pagingParameters(0, 0));
    }

    @Test
    void testOtherDialectsKeepLimitThenOffset() {
        Assertions.assertArrayEquals(new int[] { 0, 5 }, new H2SqlStatements().pagingParameters(5, 0));
        Assertions.assertArrayEquals(new int[] { 10, 20 }, new PostgreSQLSqlStatements().pagingParameters(20, 10));
        Assertions.assertArrayEquals(new int[] { 0, 0 }, new MySQLSqlStatements().pagingParameters(0, 0));
    }
}
