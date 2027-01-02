package io.apicurio.registry.services.http;

import io.apicurio.registry.rest.RestConfig;
import io.apicurio.registry.storage.error.AlreadyExistsException;
import io.apicurio.registry.storage.error.ArtifactAlreadyExistsException;
import io.apicurio.registry.storage.error.CommentAlreadyExistsException;
import io.apicurio.registry.storage.error.ContentAlreadyExistsException;
import io.apicurio.registry.storage.error.ContractRuleAlreadyExistsException;
import io.apicurio.registry.storage.error.RuleAlreadyExistsException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static java.net.HttpURLConnection.HTTP_CONFLICT;
import static java.net.HttpURLConnection.HTTP_INTERNAL_ERROR;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

public class HttpStatusCodeMapTest {

    private HttpStatusCodeMap httpStatusCodeMap;

    @BeforeEach
    void setUp() {
        httpStatusCodeMap = new HttpStatusCodeMap();
        httpStatusCodeMap.restConfig = mock(RestConfig.class);
        httpStatusCodeMap.init();
    }

    @Test
    void contentAlreadyExistsExceptionMapsToConflict() {
        assertEquals(HTTP_CONFLICT, httpStatusCodeMap.getCode(ContentAlreadyExistsException.class));
    }

    @Test
    void importAlreadyExistsExceptionsMapToConflictAndAreIgnoredForLiveness() {
        assertEquals(HTTP_CONFLICT, httpStatusCodeMap.getCode(RuleAlreadyExistsException.class));
        assertTrue(httpStatusCodeMap.isIgnored(RuleAlreadyExistsException.class));

        assertEquals(HTTP_CONFLICT, httpStatusCodeMap.getCode(CommentAlreadyExistsException.class));
        assertTrue(httpStatusCodeMap.isIgnored(CommentAlreadyExistsException.class));

        assertEquals(HTTP_CONFLICT, httpStatusCodeMap.getCode(ContractRuleAlreadyExistsException.class));
        assertTrue(httpStatusCodeMap.isIgnored(ContractRuleAlreadyExistsException.class));
    }

    @Test
    void siblingAlreadyExistsExceptionStillMapsToConflict() {
        assertEquals(HTTP_CONFLICT, httpStatusCodeMap.getCode(ArtifactAlreadyExistsException.class));
    }

    @Test
    void unmappedExceptionDefaultsToInternalError() {
        assertEquals(HTTP_INTERNAL_ERROR, httpStatusCodeMap.getCode(RuntimeException.class));
    }

    @Test
    void unregisteredAlreadyExistsSubclassInheritsParentMapping() {
        assertEquals(HTTP_CONFLICT, httpStatusCodeMap.getCode(UnregisteredAlreadyExistsException.class));
    }

    private static final class UnregisteredAlreadyExistsException extends AlreadyExistsException {
        private static final long serialVersionUID = 1L;

        private UnregisteredAlreadyExistsException(String reason) {
            super(reason);
        }
    }
}
