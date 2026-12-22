package io.apicurio.registry.storage.impl.sql;

import jakarta.interceptor.InterceptorBinding;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes each call of the annotated SQL storage bean, made inside a unit of work, one savepoint-scoped call
 * of the unit. See {@link UnitOfWorkCallInterceptor}.
 */
@InterceptorBinding
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.METHOD })
public @interface UnitOfWorkCallApply {
}
