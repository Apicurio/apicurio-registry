package io.apicurio.registry.noprofile.rest.v3;

import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.apicurio.registry.utils.tests.KafkasqlTestProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Tag;

import java.util.HashMap;
import java.util.Map;

/**
 * Runs {@link AbstractImportDuplicateBranchLivenessTest} against KafkaSQL storage (#11762).
 */
@QuarkusTest
@TestProfile(ImportDuplicateBranchLivenessKafkaSqlTest.KafkaSqlLivenessProfile.class)
@Tag(ApicurioTestTags.SLOW)
public class ImportDuplicateBranchLivenessKafkaSqlTest extends AbstractImportDuplicateBranchLivenessTest {

    /**
     * Combines KafkaSQL storage with an error threshold of 1 so a duplicate-branch import failure on either
     * persistence interceptor layer immediately fails {@code /health/live}.
     */
    public static class KafkaSqlLivenessProfile extends KafkasqlTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            Map<String, String> overrides = new HashMap<>(super.getConfigOverrides());
            overrides.put("apicurio.metrics.persistence-exception-liveness-check.error-threshold", "1");
            overrides.put(
                    "apicurio.metrics.persistence-exception-liveness-check.counter-reset-window-duration.seconds",
                    "3600");
            return overrides;
        }
    }
}
