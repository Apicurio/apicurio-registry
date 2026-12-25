package io.apicurio.registry.storage.impl.sql;

import io.apicurio.registry.util.Priorities;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

/**
 * Inside a unit of work ({@link HandleFactory#inUnitOfWork}), runs each storage method as a single handle
 * call, so the whole method is one savepoint-scoped call of the unit. A method that makes several handle
 * calls of its own (e.g. deleteAllUserData) then has all of them undone when it fails, even if the work
 * catches the failure, instead of only the call that failed. Outside units the method runs as is.
 * <p>
 * Calls the storage makes to its own methods are intercepted too; they are nested deeper than the unit's
 * direct calls, so they join the enclosing call without a savepoint of their own.
 */
@Interceptor
@UnitOfWorkCallApply
@Priority(Priorities.Interceptors.UNIT_OF_WORK_CALL)
public class UnitOfWorkCallInterceptor {

    @Inject
    HandleFactory handles;

    @AroundInvoke
    public Object intercept(InvocationContext context) throws Exception {
        if (!handles.isInUnitOfWork()) {
            return context.proceed();
        }
        return handles.withHandle(handle -> context.proceed());
    }
}
