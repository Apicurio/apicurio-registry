package io.apicurio.registry.agents.signature;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Who signed an Agent Card: the key set the verifying key came from, and the key's {@code kid}.
 * <p>
 * A {@code kid} alone is not an identity: it is chosen by whoever publishes a key set, and two key sets
 * can use the same one. The key set is identified by the URL it is fetched from (a configured JSON Web
 * Key Set URL, or the {@code jku} of a signature) without its fragment, which does not change what is
 * fetched.
 * </p>
 * <p>
 * The text form is {@code <key set URL>#<kid>}. A key set id never contains {@code #}, so the first
 * {@code #} separates the two, and the {@code kid} may contain any character.
 * </p>
 *
 * @param keySet the key set id
 * @param kid the key's {@code kid}
 */
public record SignerIdentity(String keySet, String kid) {

    public static final char SEPARATOR = '#';

    public SignerIdentity {
        if (keySet == null || keySet.isEmpty() || keySet.indexOf(SEPARATOR) >= 0) {
            throw new IllegalArgumentException("not a key set id");
        }
        if (kid == null || kid.isEmpty()) {
            throw new IllegalArgumentException("no kid");
        }
    }

    /**
     * @return the id of the key set fetched from this URL: the URL without its fragment
     */
    public static String keySetId(String url) {
        int fragment = url.indexOf(SEPARATOR);
        return fragment < 0 ? url : url.substring(0, fragment);
    }

    /**
     * Parses the text form, {@code <key set URL>#<kid>}.
     *
     * @throws IllegalArgumentException if the value has no {@code #}, the part before it is not an absolute
     *             http or https URL with a host, or the {@code kid} is empty
     */
    public static SignerIdentity parse(String value) {
        int separator = value == null ? -1 : value.indexOf(SEPARATOR);
        if (separator < 0) {
            throw new IllegalArgumentException("must be '<key set URL>#<kid>'");
        }
        String keySet = value.substring(0, separator);
        try {
            URI uri = new URI(keySet);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!("https".equals(scheme) || "http".equals(scheme)) || uri.getHost() == null) {
                throw new IllegalArgumentException("the key set must be an absolute http or https URL");
            }
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("the key set must be an absolute http or https URL");
        }
        String kid = value.substring(separator + 1);
        if (kid.isEmpty()) {
            throw new IllegalArgumentException("the kid must not be empty");
        }
        return new SignerIdentity(keySet, kid);
    }

    /**
     * @return the text form, {@code <key set URL>#<kid>}
     */
    public String id() {
        return keySet + SEPARATOR + kid;
    }

    @Override
    public String toString() {
        return id();
    }
}
