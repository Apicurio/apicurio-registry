package io.apicurio.registry.storage.impl.polling;

import io.apicurio.registry.storage.impl.polling.format.FormatVersion;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeprecatedFormatWarningTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "12 | 12 metadata files use GitOps data format version v0, deprecated since 3.4.0."
                + " Change the $type suffix to -v1, for example artifact-v0 to artifact-v1.",
        "1 | 1 metadata file uses GitOps data format version v0, deprecated since 3.4.0."
                + " Change the $type suffix to -v1, for example artifact-v0 to artifact-v1."
    })
    void detailNamesTheFileCountVersionAndConversion(int count, String expected) {
        var warning = new DeprecatedFormatWarning("repo-a", FormatVersion.V0, count, "a.registry.yaml");

        assertEquals(expected, warning.detail());
    }
}
