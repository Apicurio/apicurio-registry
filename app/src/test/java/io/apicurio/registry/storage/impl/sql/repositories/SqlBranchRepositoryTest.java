package io.apicurio.registry.storage.impl.sql.repositories;

import io.apicurio.registry.rest.RestConfig;
import io.apicurio.registry.semver.SemVerConfigProperties;
import io.apicurio.registry.storage.impl.sql.HandleFactory;
import io.apicurio.registry.storage.impl.sql.PostgreSQLSqlStatements;
import io.apicurio.registry.storage.impl.sql.SqlStatements;
import io.apicurio.registry.storage.impl.sql.jdb.Handle;
import io.apicurio.registry.storage.impl.sql.jdb.HandleCallback;
import io.apicurio.registry.storage.impl.sql.jdb.MappedQuery;
import io.apicurio.registry.storage.impl.sql.jdb.Query;
import io.apicurio.registry.storage.impl.sql.jdb.RowMapper;
import io.apicurio.registry.storage.impl.sql.jdb.RuntimeSqlException;
import io.apicurio.registry.storage.impl.sql.jdb.Update;
import io.apicurio.registry.utils.impexp.v3.BranchEntity;
import io.quarkus.security.identity.SecurityIdentity;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit test verifying {@link SqlBranchRepository#importBranch(BranchEntity)} rethrows non-PK SQL
 * exceptions after checking branch existence (#11762).
 */
class SqlBranchRepositoryTest {

    @Test
    @SuppressWarnings("unchecked")
    void importBranchRethrowsNonPrimaryKeySqlExceptions() {
        SqlStatements sqlStatements = new PostgreSQLSqlStatements();
        Handle handle = mock(Handle.class);
        HandleFactory handles = mock(HandleFactory.class);
        when(handles.withHandleNoException(any(HandleCallback.class))).thenAnswer(inv -> {
            HandleCallback<?, ?> callback = inv.getArgument(0);
            return callback.withHandle(handle);
        });

        SqlArtifactRepository artifacts = mock(SqlArtifactRepository.class);
        when(artifacts.isArtifactExistsRaw(handle, "g1", "a1")).thenReturn(true);

        Query selectBranchQuery = mock(Query.class,
                inv -> "bind".equals(inv.getMethod().getName()) ? inv.getMock() : Answers.RETURNS_DEFAULTS.answer(inv));
        MappedQuery<Object> emptyBranch = mock(MappedQuery.class);
        when(emptyBranch.findOne()).thenReturn(Optional.empty());
        when(selectBranchQuery.map(any(RowMapper.class))).thenReturn(emptyBranch);
        when(handle.createQuery(sqlStatements.selectBranch())).thenReturn(selectBranchQuery);

        Update insertBranchUpdate = mock(Update.class,
                inv -> "bind".equals(inv.getMethod().getName()) ? inv.getMock() : Answers.RETURNS_DEFAULTS.answer(inv));
        RuntimeSqlException nonPkFailure = new RuntimeSqlException(new SQLException("connection reset", "08006"));
        when(insertBranchUpdate.execute()).thenThrow(nonPkFailure);
        when(handle.createUpdate(sqlStatements.importBranch())).thenReturn(insertBranchUpdate);

        SqlBranchRepository repository = new SqlBranchRepository(handles, sqlStatements,
                LoggerFactory.getLogger(SqlBranchRepositoryTest.class), mock(SecurityIdentity.class),
                artifacts, mock(SemVerConfigProperties.class), mock(RestConfig.class));
        BranchEntity entity = BranchEntity.builder()
                .groupId("g1")
                .artifactId("a1")
                .branchId("latest")
                .systemDefined(true)
                .createdOn(1L)
                .modifiedOn(1L)
                .build();

        RuntimeSqlException thrown = assertThrows(RuntimeSqlException.class,
                () -> repository.importBranch(entity));

        assertSame(nonPkFailure, thrown);
        verify(insertBranchUpdate).execute();
    }
}
