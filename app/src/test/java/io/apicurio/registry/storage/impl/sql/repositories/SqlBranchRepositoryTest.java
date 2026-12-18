package io.apicurio.registry.storage.impl.sql.repositories;

import io.apicurio.registry.rest.RestConfig;
import io.apicurio.registry.semver.SemVerConfigProperties;
import io.apicurio.registry.storage.error.BranchAlreadyExistsException;
import io.apicurio.registry.storage.impl.sql.H2SqlStatements;
import io.apicurio.registry.storage.impl.sql.HandleFactory;
import io.apicurio.registry.storage.impl.sql.MySQLSqlStatements;
import io.apicurio.registry.storage.impl.sql.PostgreSQLSqlStatements;
import io.apicurio.registry.storage.impl.sql.SQLServerSqlStatements;
import io.apicurio.registry.storage.impl.sql.SqlStatements;
import io.apicurio.registry.storage.impl.sql.jdb.Handle;
import io.apicurio.registry.storage.impl.sql.jdb.HandleAction;
import io.apicurio.registry.storage.impl.sql.jdb.HandleCallback;
import io.apicurio.registry.storage.impl.sql.jdb.MappedQuery;
import io.apicurio.registry.storage.impl.sql.jdb.Query;
import io.apicurio.registry.storage.impl.sql.jdb.RowMapper;
import io.apicurio.registry.storage.impl.sql.jdb.RuntimeSqlException;
import io.apicurio.registry.storage.impl.sql.jdb.Update;
import io.apicurio.registry.utils.impexp.v3.BranchEntity;
import io.quarkus.security.identity.SecurityIdentity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Date;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link SqlBranchRepository#importBranch(BranchEntity)} covering the check/insert
 * race fallback where {@code isBranchExistsRaw} misses and {@code INSERT INTO branches} raises a
 * dialect-specific primary-key violation (#11762).
 */
class SqlBranchRepositoryTest {

    private static Stream<Arguments> primaryKeyViolationDialects() {
        return Stream.of(
                Arguments.of(new H2SqlStatements(),
                        "Unique index or primary key violation: \"PRIMARY_KEY_2 ON PUBLIC.BRANCHES\""),
                Arguments.of(new PostgreSQLSqlStatements(),
                        "ERROR: duplicate key value violates unique constraint \"branches_pkey\""),
                Arguments.of(new MySQLSqlStatements(),
                        "Duplicate entry 'default-a1-latest' for key 'branches.PRIMARY'"),
                Arguments.of(new SQLServerSqlStatements(),
                        "Violation of PRIMARY KEY constraint 'PK_branches'. Cannot insert duplicate key."));
    }

    @ParameterizedTest
    @MethodSource("primaryKeyViolationDialects")
    void importBranchConvertsPrimaryKeyRaceViolationAfterExistenceCheckMiss(SqlStatements sqlStatements,
            String sqlErrorMessage) {
        Handle handle = mock(Handle.class);
        SqlArtifactRepository artifactRepository = mock(SqlArtifactRepository.class);
        when(artifactRepository.isArtifactExistsRaw(handle, "g1", "a1")).thenReturn(true);

        when(handle.createQuery(sqlStatements.selectBranch())).thenReturn(new EmptyBranchQuery());
        AtomicBoolean insertInvoked = new AtomicBoolean(false);
        RuntimeSqlException pkFailure = new RuntimeSqlException(new SQLException(sqlErrorMessage));
        when(handle.createUpdate(sqlStatements.importBranch())).thenReturn(new ThrowingUpdate(pkFailure, insertInvoked));

        SqlBranchRepository repository = newRepository(handle, sqlStatements, artifactRepository);
        BranchEntity entity = branchEntity();

        BranchAlreadyExistsException ex = assertThrows(BranchAlreadyExistsException.class,
                () -> repository.importBranch(entity));

        assertTrue(insertInvoked.get(), "Expected importBranch INSERT to execute after existence check missed");
        assertEquals("g1", ex.getGroupId());
        assertEquals("a1", ex.getArtifactId());
        assertEquals("latest", ex.getBranchId());
    }

    @Test
    void importBranchRethrowsNonPrimaryKeySqlExceptions() {
        SqlStatements sqlStatements = new PostgreSQLSqlStatements();
        Handle handle = mock(Handle.class);
        SqlArtifactRepository artifactRepository = mock(SqlArtifactRepository.class);
        when(artifactRepository.isArtifactExistsRaw(handle, "g1", "a1")).thenReturn(true);

        when(handle.createQuery(sqlStatements.selectBranch())).thenReturn(new EmptyBranchQuery());
        AtomicBoolean insertInvoked = new AtomicBoolean(false);
        RuntimeSqlException nonPkFailure = new RuntimeSqlException(new SQLException("connection reset", "08006"));
        when(handle.createUpdate(sqlStatements.importBranch()))
                .thenReturn(new ThrowingUpdate(nonPkFailure, insertInvoked));

        SqlBranchRepository repository = newRepository(handle, sqlStatements, artifactRepository);
        BranchEntity entity = branchEntity();

        RuntimeSqlException thrown = assertThrows(RuntimeSqlException.class,
                () -> repository.importBranch(entity));

        assertTrue(insertInvoked.get(), "Expected importBranch INSERT to execute after existence check missed");
        assertSame(nonPkFailure, thrown);
    }

    private static SqlBranchRepository newRepository(Handle handle, SqlStatements sqlStatements,
            SqlArtifactRepository artifactRepository) {
        return new SqlBranchRepository(
                new DirectHandleFactory(handle),
                sqlStatements,
                LoggerFactory.getLogger(SqlBranchRepositoryTest.class),
                mock(SecurityIdentity.class),
                artifactRepository,
                mock(SemVerConfigProperties.class),
                mock(RestConfig.class));
    }

    private static BranchEntity branchEntity() {
        return BranchEntity.builder()
                .groupId("g1")
                .artifactId("a1")
                .branchId("latest")
                .systemDefined(true)
                .createdOn(1L)
                .modifiedOn(1L)
                .build();
    }

    private static final class EmptyBranchQuery implements Query {
        @Override
        public Query setFetchSize(int size) {
            return this;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> MappedQuery<T> map(RowMapper<T> mapper) {
            MappedQuery<T> mappedQuery = mock(MappedQuery.class);
            when(mappedQuery.findOne()).thenReturn(Optional.empty());
            return mappedQuery;
        }

        @Override
        public <T> MappedQuery<T> mapTo(Class<T> someClass) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Query bind(int position, String value) {
            return this;
        }

        @Override
        public Query bind(int position, Long value) {
            return this;
        }

        @Override
        public Query bind(int position, Integer value) {
            return this;
        }

        @Override
        public Query bind(int position, Enum<?> value) {
            return this;
        }

        @Override
        public Query bind(int position, Date value) {
            return this;
        }

        @Override
        public Query bind(int position, byte[] value) {
            return this;
        }

        @Override
        public Query bind(int position, Boolean value) {
            return this;
        }
    }

    private static final class ThrowingUpdate implements Update {
        private final RuntimeSqlException exception;
        private final AtomicBoolean invoked;

        private ThrowingUpdate(RuntimeSqlException exception, AtomicBoolean invoked) {
            this.exception = exception;
            this.invoked = invoked;
        }

        @Override
        public int execute() {
            invoked.set(true);
            throw exception;
        }

        @Override
        public void executeNoUpdate() {
            execute();
        }

        @Override
        public Update bind(int position, String value) {
            return this;
        }

        @Override
        public Update bind(int position, Long value) {
            return this;
        }

        @Override
        public Update bind(int position, Integer value) {
            return this;
        }

        @Override
        public Update bind(int position, Enum<?> value) {
            return this;
        }

        @Override
        public Update bind(int position, Date value) {
            return this;
        }

        @Override
        public Update bind(int position, byte[] value) {
            return this;
        }

        @Override
        public Update bind(int position, Boolean value) {
            return this;
        }
    }

    private static final class DirectHandleFactory implements HandleFactory {
        private final Handle handle;

        private DirectHandleFactory(Handle handle) {
            this.handle = handle;
        }

        @Override
        public <R, X extends Exception> R withHandle(HandleCallback<R, X> callback) throws X {
            return callback.withHandle(handle);
        }

        @Override
        public <R, X extends Exception> R withHandleNoException(HandleCallback<R, X> callback) {
            try {
                return callback.withHandle(handle);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public <X extends Exception> void withHandleNoException(HandleAction<X> callback) {
            try {
                callback.withHandle(handle);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }
}
