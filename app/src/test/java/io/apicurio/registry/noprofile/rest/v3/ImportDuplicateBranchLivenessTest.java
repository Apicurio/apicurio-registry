package io.apicurio.registry.noprofile.rest.v3;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;

import java.util.Map;

/**
 * Runs {@link AbstractImportDuplicateBranchLivenessTest} against default SQL storage.
 */
@QuarkusTest
@TestProfile(ImportDuplicateBranchLivenessTest.LivenessThresholdProfile.class)
public class ImportDuplicateBranchLivenessTest extends AbstractImportDuplicateBranchLivenessTest {

    /**
     * Lowers the liveness threshold to 1 so even two unignored persistence exceptions would drive
     * {@code /health/live} to DOWN immediately.
     */
    public static class LivenessThresholdProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "apicurio.metrics.persistence-exception-liveness-check.error-threshold", "1",
                    "apicurio.metrics.persistence-exception-liveness-check.counter-reset-window-duration.seconds", "3600");
        }
    }
}
