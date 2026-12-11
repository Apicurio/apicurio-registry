package io.apicurio.registry.agents.a2a.signature;

import io.apicurio.registry.agents.signature.SignerIdentity;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.commons.codec.digest.DigestUtils;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Verifies Agent Card signatures against the trusted keys of {@link TrustedKeyService}.
 * <p>
 * Nothing is stored: which keys signed a card is computed when it is read, from its content and the
 * current keys, so labels and metadata cannot create or remove a verified signer, and a key removed
 * from the trusted key sets stops counting once the key set is fetched again. Results for discovery are
 * cached by content digest, in a bounded cache, and
 * computed again when the epoch of the trusted keys has changed.
 * </p>
 * <p>
 * When no key source is configured, nothing is verified and nothing is fetched.
 * </p>
 */
@ApplicationScoped
public class AgentCardSignatureService {

    @Inject
    AgentCardSignatureConfig config;

    @Inject
    TrustedKeyService trustedKeys;

    private Map<String, CachedSigners> verifiedSignersCache;

    @PostConstruct
    void init() {
        int maxSize = Math.max(1, config.getCacheMaxSize());
        verifiedSignersCache = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedSigners> eldest) {
                return size() > maxSize;
            }
        };
    }

    public boolean isVerificationConfigured() {
        return config.isVerificationConfigured();
    }

    /**
     * @return whether this key set id is that of a configured JSON Web Key Set URL, rather than of a
     *         {@code jku}
     */
    public boolean isConfiguredKeySet(String keySet) {
        return config.getJwksUrls().stream().map(SignerIdentity::keySetId).anyMatch(keySet::equals);
    }

    /**
     * Verifies every signature of the card, without caching.
     */
    public AgentCardSignatureVerifier.Result verify(String cardJson) {
        if (!config.isVerificationConfigured()) {
            // No key can be found, so nothing is looked up.
            return AgentCardSignatureVerifier.verify(cardJson, (kid, jku) -> List.of(),
                    config.getAllowedAlgorithms());
        }
        return AgentCardSignatureVerifier.verify(cardJson, trustedKeys::keys, config.getAllowedAlgorithms());
    }

    /**
     * @return the distinct signers ({@code <key set URL>#<kid>}, see {@link SignerIdentity}) of the card's
     *         signatures that verify now, or {@code null} when no key source is configured
     */
    public List<String> verifiedSigners(String cardJson) {
        if (!config.isVerificationConfigured() || cardJson == null) {
            return null;
        }
        String digest = DigestUtils.sha256Hex(cardJson);
        CachedSigners cached;
        synchronized (verifiedSignersCache) {
            cached = verifiedSignersCache.get(digest);
        }
        // Only the key sets this card's signatures name are refreshed, not every jku ever seen.
        trustedKeys.refreshExpired(cached == null ? Set.of() : cached.jkus());
        long epoch = trustedKeys.epoch();
        if (cached != null && cached.epoch() == epoch) {
            return cached.signers();
        }
        Set<String> jkus = new LinkedHashSet<>();
        List<String> verified = AgentCardSignatureVerifier.verify(cardJson, (kid, jku) -> {
            if (jku != null) {
                jkus.add(jku);
            }
            return trustedKeys.keys(kid, jku);
        }, config.getAllowedAlgorithms()).verifiedSigners().stream().map(SignerIdentity::id).toList();
        // Cache only against the epoch the result was computed with: a key set refreshed meanwhile
        // (for an unknown kid, or a jku seen for the first time) must not have its result stored under
        // the older epoch.
        if (trustedKeys.epoch() == epoch) {
            synchronized (verifiedSignersCache) {
                verifiedSignersCache.put(digest, new CachedSigners(epoch, Set.copyOf(jkus), verified));
            }
        }
        return verified;
    }

    /**
     * The verified signers of a card, the epoch they were computed at, and the {@code jku}s its signatures
     * named, which are the only {@code jku} key sets whose expiry can change the result.
     */
    private record CachedSigners(long epoch, Set<String> jkus, List<String> signers) {
    }
}
