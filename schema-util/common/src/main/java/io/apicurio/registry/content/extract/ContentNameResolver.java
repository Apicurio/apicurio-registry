package io.apicurio.registry.content.extract;

import io.apicurio.registry.content.ContentHandle;

/**
 * Determines the name that a piece of content declares as its identity, for artifact types whose artifact ID is
 * bound to that name (for example an Agent Skill's {@code name}).
 */
@FunctionalInterface
public interface ContentNameResolver {

    /**
     * Returns the name declared in the content.
     *
     * @param content the content
     * @return the declared name, never {@code null} or empty
     * @throws UnresolvableContentNameException if the content does not declare a name that can be trusted, for
     *         example because it cannot be parsed
     */
    String resolveName(ContentHandle content) throws UnresolvableContentNameException;
}
