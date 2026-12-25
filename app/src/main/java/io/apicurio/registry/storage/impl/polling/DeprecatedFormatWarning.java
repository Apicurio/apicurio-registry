package io.apicurio.registry.storage.impl.polling;

import io.apicurio.registry.storage.impl.polling.format.DataFormat;
import io.apicurio.registry.storage.impl.polling.format.FormatVersion;
import io.apicurio.registry.storage.impl.polling.model.Type;

import java.util.Locale;

/**
 * Metadata files in one source that use a deprecated data format version. One per source and version per load.
 *
 * @param source      source ID (e.g., repository ID) of the files
 * @param version     the deprecated data format version
 * @param count       number of metadata files in the source that use the version
 * @param examplePath path of one of those files, the first in sorted order
 */
public record DeprecatedFormatWarning(String source, FormatVersion version, int count, String examplePath) {

    /**
     * Returns a human-readable description of the warning and how to resolve it.
     */
    public String detail() {
        return String.format(Locale.ROOT, "%d metadata %s GitOps data format version %s, deprecated since %s."
                        + " Change the $type suffix to -%s, for example %s to %s.",
                count, count == 1 ? "file uses" : "files use", version.id(), version.deprecatedIn(),
                FormatVersion.current().id(), DataFormat.typeName(Type.ARTIFACT, version), Type.ARTIFACT.getType());
    }
}
