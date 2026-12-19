package io.apicurio.registry.ccompat.rest.v7.impl;

import io.apicurio.registry.auth.Authorized;
import io.apicurio.registry.auth.AuthorizedLevel;
import io.apicurio.registry.auth.AuthorizedStyle;
import io.apicurio.registry.ccompat.rest.v7.beans.RegisterSchemaRequest;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Verifies authorization annotations on {@link CompatibilityResourceImpl} endpoints.
 */
class CompatibilityResourceAuthTest {

    @Test
    void checkAllCompatibilityRequiresReadLevelMatchingCheckCompatibility() throws Exception {
        Method checkAll = CompatibilityResourceImpl.class.getMethod(
                "checkAllCompatibility",
                String.class, Boolean.class, Boolean.class, String.class, RegisterSchemaRequest.class);
        Method checkOne = CompatibilityResourceImpl.class.getMethod(
                "checkCompatibility",
                String.class, String.class, Boolean.class, Boolean.class, String.class, RegisterSchemaRequest.class);

        Authorized checkAllAuth = checkAll.getAnnotation(Authorized.class);
        Authorized checkOneAuth = checkOne.getAnnotation(Authorized.class);

        assertNotNull(checkAllAuth);
        assertNotNull(checkOneAuth);
        assertEquals(AuthorizedStyle.ArtifactOnly, checkAllAuth.style());
        assertEquals(AuthorizedLevel.Read, checkAllAuth.level());
        assertEquals(checkOneAuth.style(), checkAllAuth.style());
        assertEquals(checkOneAuth.level(), checkAllAuth.level());
    }
}
