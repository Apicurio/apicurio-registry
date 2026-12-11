package io.apicurio.registry.noprofile.ccompat.rest.v7;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Verifies that configuring an invalid page size of 0 is clamped to 1 and that multi-page
 * collection gathers every version across pages without hanging.
 */
@QuarkusTest
@TestProfile(CCompatV7ClampedPageSizeTest.ClampedPageSizeProfile.class)
public class CCompatV7ClampedPageSizeTest extends AbstractResourceTestBase {

    public static class ClampedPageSizeProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("apicurio.ccompat.subject-versions-page-size", "0");
        }
    }

    private static final int VERSION_COUNT = 6;

    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    @Test
    public void testClampedPageSizeCollectsAllPages() {
        String subject = TestUtils.generateSubject();

        for (int i = 1; i <= VERSION_COUNT; i++) {
            CCompatV7LargeSubjectTest.registerVersion(subject, i);
        }

        CCompatV7LargeSubjectTest.verifyListAndDelete(subject, VERSION_COUNT);
    }
}
