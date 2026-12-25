package io.apicurio.registry.contracts.odcs;

import io.apicurio.registry.model.ArtifactId;
import io.apicurio.registry.model.BranchId;
import io.apicurio.registry.model.GA;
import io.apicurio.registry.model.GAV;
import io.apicurio.registry.model.GroupId;
import io.apicurio.registry.model.VersionId;
import io.apicurio.registry.storage.RegistryStorage;
import io.apicurio.registry.storage.RegistryStorage.RetrievalBehavior;
import io.apicurio.registry.storage.error.BranchNotFoundException;
import io.apicurio.registry.storage.error.NotFoundException;
import io.apicurio.registry.storage.error.VersionNotFoundException;

/**
 * Parses ODCS {@code schemas[].location} values.
 * <p>
 * Supported forms: {@code [groupId/]artifactId[:versionOrBranch]}. Group may be omitted
 * (defaults to {@code defaultGroupId}). Version/branch expression is optional.
 */
public final class OdcsSchemaLocations {

    private static final String[] INVALID = new String[0];

    private OdcsSchemaLocations() {
    }

    /**
     * @return {@code [groupId, artifactId]}, or an empty array if {@code location} is invalid
     */
    public static String[] parse(String location, String defaultGroupId) {
        if (location == null || location.isBlank()) {
            return INVALID;
        }
        String withoutVersion = location.contains(":")
                ? location.substring(0, location.indexOf(':'))
                : location;
        if (withoutVersion.isBlank()) {
            return INVALID;
        }

        String schemaGroupId;
        String schemaArtifactId;
        int slashIdx = withoutVersion.indexOf('/');
        if (slashIdx >= 0) {
            schemaGroupId = withoutVersion.substring(0, slashIdx);
            schemaArtifactId = withoutVersion.substring(slashIdx + 1);
            if (schemaArtifactId.contains("/")) {
                return INVALID;
            }
        } else {
            schemaGroupId = defaultGroupId;
            schemaArtifactId = withoutVersion;
        }

        if (schemaGroupId == null || schemaGroupId.isBlank()
                || schemaArtifactId.isBlank()) {
            return INVALID;
        }
        return new String[] { schemaGroupId, schemaArtifactId };
    }

    /**
     * @return whether {@code parsed} names a valid group and artifact ID, so that it can address a
     *         registry artifact
     */
    public static boolean isValid(String[] parsed) {
        return parsed != null && parsed.length == 2 && GroupId.isValid(parsed[0])
                && ArtifactId.isValid(parsed[1]);
    }

    /**
     * Resolves the version {@code location} names in the given artifact: a version, a branch
     * ({@code branch=name}, or a name that is not a version), or the latest version when the location
     * names none.
     *
     * @return the resolved version
     * @throws NotFoundException if the artifact, version or branch does not exist, or the location
     *         names text that is not a valid branch ID
     */
    public static String resolveVersion(RegistryStorage storage, String location, String groupId,
            String artifactId) {
        String versionExpression = versionExpressionOf(location);
        GA ga = new GA(groupId, artifactId);

        if (versionExpression != null) {
            if (versionExpression.contains("=")) {
                return branchTip(storage, ga, versionExpression.split("=", 2)[1]);
            }
            if (VersionId.isValid(versionExpression)) {
                try {
                    storage.getArtifactVersionMetaData(groupId, artifactId, versionExpression);
                    return versionExpression;
                } catch (VersionNotFoundException e) {
                    // Not a version: try it as a branch name
                }
            }
            return branchTip(storage, ga, versionExpression);
        }

        // No version given: the latest version (the order of getArtifactVersions is not defined)
        return storage.getBranchTip(ga, BranchId.LATEST, RetrievalBehavior.SKIP_DISABLED_LATEST)
                .getRawVersionId();
    }

    private static String branchTip(RegistryStorage storage, GA ga, String branchName) {
        // Text that cannot be a branch ID (such as the rest of a URL, or an empty branch=) names no branch
        if (!BranchId.isValid(branchName)) {
            throw new BranchNotFoundException(ga.getRawGroupIdWithDefaultString(), ga.getRawArtifactId(),
                    branchName);
        }
        GAV gav = storage.getBranchTip(ga, new BranchId(branchName), RetrievalBehavior.SKIP_DISABLED_LATEST);
        return gav.getRawVersionId();
    }

    private static String versionExpressionOf(String location) {
        if (location != null && location.contains(":")) {
            String afterColon = location.substring(location.indexOf(':') + 1);
            if (!afterColon.isBlank()) {
                return afterColon;
            }
        }
        return null;
    }
}
