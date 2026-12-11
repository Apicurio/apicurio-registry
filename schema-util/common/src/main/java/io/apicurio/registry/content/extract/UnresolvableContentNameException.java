package io.apicurio.registry.content.extract;

/**
 * Thrown by a {@link ContentNameResolver} when the content does not declare a name that can be trusted. The
 * message is shown to API clients, so it must describe the content problem only.
 */
public class UnresolvableContentNameException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public UnresolvableContentNameException(String message) {
        super(message);
    }
}
