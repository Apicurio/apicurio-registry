package io.apicurio.registry.storage.impl.polling;

import lombok.Getter;

import java.util.Collections;
import java.util.List;

/**
 * Represents the result of processing data files.
 * Contains success status, any errors encountered during processing,
 * and warnings that do not fail the processing.
 */
@Getter
public class PollingProcessingResult {

    /**
     * Whether the processing was successful (no errors).
     */
    private final boolean successful;

    /**
     * Structured errors encountered during processing.
     */
    private final List<PollingError> errors;

    /**
     * Warnings about the processed files, reported whether or not the processing was successful.
     */
    private final List<DeprecatedFormatWarning> warnings;

    private final int groupCount;
    private final int artifactCount;
    private final int versionCount;

    private PollingProcessingResult(boolean successful, List<PollingError> errors,
                                    List<DeprecatedFormatWarning> warnings,
                                    int groupCount, int artifactCount, int versionCount) {
        this.successful = successful;
        this.errors = errors;
        this.warnings = warnings;
        this.groupCount = groupCount;
        this.artifactCount = artifactCount;
        this.versionCount = versionCount;
    }

    /**
     * Creates a successful processing result with load statistics.
     */
    public static PollingProcessingResult success(int groupCount, int artifactCount, int versionCount,
                                                  List<DeprecatedFormatWarning> warnings) {
        return new PollingProcessingResult(true, Collections.emptyList(), warnings,
                groupCount, artifactCount, versionCount);
    }

    /**
     * Creates a failed processing result with the given errors and warnings.
     */
    public static PollingProcessingResult failure(List<PollingError> errors, List<DeprecatedFormatWarning> warnings) {
        return new PollingProcessingResult(false,
                errors != null ? errors : Collections.emptyList(), warnings,
                0, 0, 0);
    }
}
