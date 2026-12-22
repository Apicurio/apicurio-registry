package io.apicurio.registry.agents.a2a.signature;

import io.apicurio.registry.agents.signature.SignerIdentity;
import io.apicurio.registry.utils.StringUtil;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.commons.codec.digest.DigestUtils;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.lang.JoseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * The trusted public keys: the JSON Web Key Sets of {@code apicurio.a2a.signature-verification.jwks-urls},
 * and the key set named by a signature's {@code jku} when its host is in
 * {@code apicurio.a2a.signature-verification.jku-allowed-hosts}. A {@code jku} on any other host is never
 * fetched.
 * <p>
 * Each key set is fetched when first needed and again once it is older than
 * {@code apicurio.a2a.signature-verification.cache.ttl.seconds}. A signature naming a {@code kid} found in
 * no key set refreshes the key sets early, at most once per key set in that period, so rotated keys are
 * picked up without letting unknown {@code kid}s trigger a fetch each. When a refresh fails, the keys last
 * fetched are kept for one more time-to-live, so a short outage of a publisher's key set does not reject
 * its cards; past that, or if the key set was never fetched, it contributes no keys until it is fetched
 * successfully: verification fails closed. Keys removed from a key set that is served stop counting at
 * the next successful fetch, whatever the grace period.
 * </p>
 * <p>
 * At most {@link #MAX_JKU_SOURCES} {@code jku} key sets are kept. When a new one is needed, a key set that
 * failed to load is dropped first, otherwise the least recently used one, so neither failed nor inactive
 * {@code jku}s can keep a new one from being fetched.
 * </p>
 * <p>
 * {@link #epoch()} changes whenever the keys of any key set change, including when a key set that
 * contributed keys is dropped, so results computed from the keys can be cached against it.
 * </p>
 */
@ApplicationScoped
public class TrustedKeyService {

    private static final Logger log = LoggerFactory.getLogger(TrustedKeyService.class);

    /** Upper bound on the distinct {@code jku} key sets kept, so signatures cannot grow the cache. */
    static final int MAX_JKU_SOURCES = 64;

    @Inject
    AgentCardSignatureConfig config;

    @Inject
    JwksFetcher fetcher;

    private final Map<String, KeySource> configuredSources = new ConcurrentHashMap<>();
    /** In access order, least recently used first. Guarded by itself. */
    private final LinkedHashMap<String, KeySource> jkuSources = new LinkedHashMap<>(16, 0.75f, true);
    private final AtomicLong epoch = new AtomicLong();
    /** The time, in nanoseconds; replaced in tests. */
    LongSupplier clock = System::nanoTime;

    /**
     * @return the trusted keys with this {@code kid}, each with the id of its key set (the URL it was
     *         fetched from, without fragment), refreshing the key sets once, within the rate limit,
     *         when none has it
     */
    public List<AgentCardSignatureVerifier.TrustedKey> keys(String kid, String jku) {
        List<KeySource> sources = sourcesFor(jku);
        List<AgentCardSignatureVerifier.TrustedKey> found = matching(sources, kid, false);
        if (found.isEmpty()) {
            found = matching(sources, kid, true);
        }
        return found;
    }

    /**
     * Refreshes the configured key sets whose time-to-live has passed, and those of the given {@code jku}s
     * that are kept. Other {@code jku} key sets are left alone, so that the outage of an unrelated
     * publisher's key set does not slow down the verification of every card.
     *
     * @param jkus the {@code jku}s the signatures being verified named
     */
    public void refreshExpired(Collection<String> jkus) {
        for (String url : config.getJwksUrls()) {
            configuredSource(url).current(false);
        }
        for (String jku : jkus) {
            KeySource source;
            synchronized (jkuSources) {
                source = jkuSources.get(SignerIdentity.keySetId(jku));
            }
            if (source != null) {
                source.current(false);
            }
        }
    }

    /**
     * @return a value that changes whenever the keys of a key set change
     */
    public long epoch() {
        return epoch.get();
    }

    /**
     * @return the number of {@code jku} key sets kept
     */
    int jkuSourceCount() {
        synchronized (jkuSources) {
            return jkuSources.size();
        }
    }

    private List<AgentCardSignatureVerifier.TrustedKey> matching(List<KeySource> sources, String kid,
            boolean refreshOnMiss) {
        List<AgentCardSignatureVerifier.TrustedKey> found = new ArrayList<>();
        for (KeySource source : sources) {
            for (JsonWebKey key : source.current(refreshOnMiss)) {
                if (kid.equals(key.getKeyId())) {
                    found.add(new AgentCardSignatureVerifier.TrustedKey(key, source.keySet));
                }
            }
        }
        return found;
    }

    private List<KeySource> sourcesFor(String jku) {
        List<KeySource> sources = new ArrayList<>();
        for (String url : config.getJwksUrls()) {
            sources.add(configuredSource(url));
        }
        if (jku != null && isAllowedJku(jku)) {
            sources.add(jkuSource(SignerIdentity.keySetId(jku)));
        }
        return sources;
    }

    private KeySource jkuSource(String jku) {
        synchronized (jkuSources) {
            KeySource source = jkuSources.get(jku);
            if (source == null) {
                if (jkuSources.size() >= MAX_JKU_SOURCES) {
                    evictOne();
                }
                source = new KeySource(jku);
                jkuSources.put(jku, source);
            }
            return source;
        }
    }

    /**
     * Drops the least recently used {@code jku} key set that failed to load, or else the least recently
     * used one. Dropping one that had keys changes the epoch: results computed with its keys would
     * otherwise never be checked against it again.
     */
    private void evictOne() {
        KeySource victim = null;
        for (KeySource source : jkuSources.values()) {
            if (source.isFailed()) {
                victim = source;
                break;
            }
        }
        if (victim == null) {
            victim = jkuSources.values().iterator().next();
        }
        jkuSources.remove(victim.url);
        if (!victim.isFailed()) {
            epoch.incrementAndGet();
        }
    }

    private KeySource configuredSource(String url) {
        return configuredSources.computeIfAbsent(url, KeySource::new);
    }

    /**
     * @return whether the {@code jku} names a host of the allow-list: an exact host name, or a subdomain of
     *         a {@code *.domain} entry. Nothing that does not parse as a URL with a host is allowed.
     */
    boolean isAllowedJku(String jku) {
        String host;
        try {
            host = new URI(jku).getHost();
        } catch (Exception e) {
            return false;
        }
        if (StringUtil.isEmpty(host)) {
            return false;
        }
        String name = host.toLowerCase(Locale.ROOT);
        if (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        for (String entry : config.getJkuAllowedHosts()) {
            String allowed = entry.toLowerCase(Locale.ROOT);
            if (allowed.startsWith("*.")) {
                String suffix = allowed.substring(1);
                if (name.endsWith(suffix) && name.length() > suffix.length()) {
                    return true;
                }
            } else if (name.equals(allowed)) {
                return true;
            }
        }
        return false;
    }

    /**
     * One key set URL and its last fetch.
     */
    private final class KeySource {

        private final String url;
        private final String keySet;
        private volatile List<JsonWebKey> keys = List.of();
        private volatile String fingerprint;
        private volatile long fetchedAt;
        /** When the keys were last fetched successfully; the grace period after a failure runs from it. */
        private volatile long succeededAt;
        private volatile long earlyRefreshAt;
        private volatile boolean earlyRefreshed;
        private volatile boolean fetched;

        private KeySource(String url) {
            this.url = url;
            this.keySet = SignerIdentity.keySetId(url);
        }

        /** Whether the last fetch failed, so the key set contributes no keys. */
        boolean isFailed() {
            return fetched && fingerprint == null;
        }

        List<JsonWebKey> current(boolean refreshOnMiss) {
            long now = clock.getAsLong();
            long ttl = config.getCacheTtlSeconds() * 1_000_000_000L;
            if (!fetched || now - fetchedAt >= ttl) {
                refresh(false);
            } else if (refreshOnMiss && (!earlyRefreshed || now - earlyRefreshAt >= ttl)) {
                refresh(true);
            }
            return keys;
        }

        private synchronized void refresh(boolean early) {
            long now = clock.getAsLong();
            long ttl = config.getCacheTtlSeconds() * 1_000_000_000L;
            // Another thread may have refreshed while this one waited.
            boolean recent = early ? earlyRefreshed && now - earlyRefreshAt < ttl : now - fetchedAt < ttl;
            if (fetched && recent) {
                return;
            }
            if (early) {
                earlyRefreshAt = now;
                earlyRefreshed = true;
            }
            List<JsonWebKey> newKeys;
            String newFingerprint;
            try {
                String body = fetcher.fetch(url);
                newKeys = List.copyOf(new JsonWebKeySet(body).getJsonWebKeys());
                newFingerprint = DigestUtils.sha256Hex(body);
            } catch (JwksFetcher.JwksFetchException | JoseException | RuntimeException e) {
                String reason = e instanceof JoseException ? "not a valid JSON Web Key Set" : e.getMessage();
                // The keys last fetched stay trusted for one more time-to-live after they expired.
                if (fingerprint != null && now - succeededAt < 2 * ttl) {
                    log.warn("Could not refresh the JSON Web Key Set {}: {}. The keys last fetched are still "
                            + "trusted for a grace period.", url, reason);
                    fetchedAt = clock.getAsLong();
                    return;
                }
                log.warn("Could not load the JSON Web Key Set {}: {}. Its keys are not trusted until it loads.",
                        url, reason);
                newKeys = List.of();
                newFingerprint = null;
            }
            keys = newKeys;
            fetchedAt = clock.getAsLong();
            if (newFingerprint != null) {
                succeededAt = fetchedAt;
            }
            fetched = true;
            if (!Objects.equals(fingerprint, newFingerprint)) {
                fingerprint = newFingerprint;
                epoch.incrementAndGet();
            }
        }
    }
}
