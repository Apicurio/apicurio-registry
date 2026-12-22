package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.cdi.Current;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.dto.GroupMetaDataDto;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.List;

/**
 * A storage operation made of several storage calls, each its own handle call, like
 * {@code deleteAllUserData}. Bound to {@link UnitOfWorkCallInterceptor} as {@link SqlRegistryStorage} is,
 * so inside a unit of work the whole operation is one savepoint-scoped call.
 */
@ApplicationScoped
@UnitOfWorkCallApply
public class MultiCallStorageOperation {

    @Inject
    @Current
    RegistryStorage storage;

    /**
     * Creates the groups in order; fails on the first one that already exists.
     */
    public void createGroups(List<GroupMetaDataDto> groups) {
        for (GroupMetaDataDto group : groups) {
            storage.createGroup(group);
        }
    }
}
