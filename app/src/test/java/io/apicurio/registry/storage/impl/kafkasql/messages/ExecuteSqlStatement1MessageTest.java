package io.apicurio.registry.storage.impl.kafkasql.messages;

import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.impl.sql.SqlRegistryStorage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class ExecuteSqlStatement1MessageTest {

    private static final String SQL = "UPDATE artifacts SET description = 'x' WHERE groupId = 'g'";

    @Test
    void dispatchToExecutesSqlAndReturnsNull() {
        SqlRegistryStorage storage = mock(SqlRegistryStorage.class);
        ExecuteSqlStatement1Message message = ExecuteSqlStatement1Message.builder().sql(SQL).build();

        Object result = message.dispatchTo(storage);

        assertNull(result);
        verify(storage).executeSqlStatement(SQL);
        verifyNoMoreInteractions(storage);
    }

    @Test
    void dispatchToRejectsNonSqlStorage() {
        RegistryStorage storage = mock(RegistryStorage.class);
        ExecuteSqlStatement1Message message = ExecuteSqlStatement1Message.builder().sql(SQL).build();

        assertThrows(ClassCastException.class, () -> message.dispatchTo(storage));
    }

    @Test
    void dispatchToPropagatesStorageErrors() {
        SqlRegistryStorage storage = mock(SqlRegistryStorage.class);
        doThrow(new IllegalStateException("boom")).when(storage).executeSqlStatement(SQL);
        ExecuteSqlStatement1Message message = ExecuteSqlStatement1Message.builder().sql(SQL).build();

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> message.dispatchTo(storage));
        assertEquals("boom", e.getMessage());
    }
}
