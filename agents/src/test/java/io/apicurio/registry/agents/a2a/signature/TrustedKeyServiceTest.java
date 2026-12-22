package io.apicurio.registry.agents.a2a.signature;

import org.jose4j.jwk.PublicJsonWebKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TrustedKeyServiceTest {

    private static final String HOST = "https://keys.example.com";
    private static final String GOOD = HOST + "/good/jwks.json";

    static AgentCardSignatureConfig config(List<String> jwksUrls, int ttlSeconds) {
        AgentCardSignatureConfig config = new AgentCardSignatureConfig();
        config.modeValue = "verify-if-present";
        config.allowedAlgs = List.of("ES256", "EdDSA", "RS256", "PS256");
        config.jwksUrls = Optional.of(jwksUrls);
        config.jkuAllowedHosts = Optional.of(List.of("keys.example.com"));
        config.cacheTtlSeconds = 300;
        config.cacheMaxSize = 100;
        config.fetchTimeoutSeconds = 5;
        config.fetchMaxSizeBytes = 65536;
        config.validate();
        // Set after validation, which refuses zero: tests use it to make every key set always expired.
        config.cacheTtlSeconds = ttlSeconds;
        return config;
    }

    static TrustedKeyService service(AgentCardSignatureConfig config, JwksFetcher fetcher) {
        TrustedKeyService service = new TrustedKeyService();
        service.config = config;
        service.fetcher = fetcher;
        return service;
    }

    @Test
    void jkuAllowListMatchesExactHostsAndSubdomainWildcards() {
        AgentCardSignatureConfig config = new AgentCardSignatureConfig();
        config.jkuAllowedHosts = Optional.of(List.of("keys.example.com", "*.trusted.example"));
        TrustedKeyService service = new TrustedKeyService();
        service.config = config;

        assertTrue(service.isAllowedJku("https://keys.example.com/jwks.json"));
        assertTrue(service.isAllowedJku("https://KEYS.example.com./jwks.json"));
        assertTrue(service.isAllowedJku("https://a.trusted.example/jwks.json"));
        assertFalse(service.isAllowedJku("https://trusted.example/jwks.json"));
        assertFalse(service.isAllowedJku("https://keys.example.com.evil.example/jwks.json"));
        assertFalse(service.isAllowedJku("https://evilkeys.example.com/jwks.json"));
        assertFalse(service.isAllowedJku("not a url"));
    }

    /** Failed {@code jku}s are dropped first, so they cannot keep a legitimate one from being fetched. */
    @Test
    void failedJkusDoNotHoldTheSlotsOfANewOne() throws Exception {
        PublicJsonWebKey key = TestCardSigner.generateKey("ES256", "good-kid");
        JwksFetcher fetcher = mock(JwksFetcher.class);
        when(fetcher.fetch(startsWith(HOST + "/bad/"))).thenThrow(new JwksFetcher.JwksFetchException("HTTP status 404"));
        when(fetcher.fetch(GOOD)).thenReturn(TestCardSigner.jwks(key));
        TrustedKeyService service = service(config(List.of(), 300), fetcher);
        long epoch = service.epoch();

        for (int i = 0; i < TrustedKeyService.MAX_JKU_SOURCES; i++) {
            assertEquals(List.of(), service.keys("bad-kid", HOST + "/bad/" + i));
        }
        assertEquals(TrustedKeyService.MAX_JKU_SOURCES, service.jkuSourceCount());

        assertEquals(List.of("good-kid"),
                service.keys("good-kid", GOOD).stream().map(k -> k.key().getKeyId()).toList());
        assertEquals(List.of(GOOD), service.keys("good-kid", GOOD + "#ignored").stream()
                .map(AgentCardSignatureVerifier.TrustedKey::keySet).toList());
        assertEquals(TrustedKeyService.MAX_JKU_SOURCES, service.jkuSourceCount());
        verify(fetcher, times(1)).fetch(GOOD);
        // Dropping a key set that contributed no keys does not invalidate cached results; loading the good
        // one does.
        assertEquals(epoch + 1, service.epoch());
    }

    /** When every slot holds a working key set, the least recently used one makes room. */
    @Test
    void leastRecentlyUsedJkuIsDroppedAndTheEpochChanges() throws Exception {
        PublicJsonWebKey key = TestCardSigner.generateKey("ES256", "kid");
        JwksFetcher fetcher = mock(JwksFetcher.class);
        when(fetcher.fetch(anyString())).thenReturn(TestCardSigner.jwks(key));
        TrustedKeyService service = service(config(List.of(), 300), fetcher);

        for (int i = 0; i < TrustedKeyService.MAX_JKU_SOURCES; i++) {
            service.keys("kid", HOST + "/" + i);
        }
        // Touch the first one, so the second is now the least recently used.
        service.keys("kid", HOST + "/0");
        long epoch = service.epoch();

        assertEquals(1, service.keys("kid", HOST + "/new").size());
        assertEquals(TrustedKeyService.MAX_JKU_SOURCES, service.jkuSourceCount());
        assertNotEquals(epoch, service.epoch());

        service.keys("kid", HOST + "/0");
        verify(fetcher, times(1)).fetch(HOST + "/0");
        service.keys("kid", HOST + "/1");
        verify(fetcher, times(2)).fetch(HOST + "/1");
    }

    /** A failed refresh keeps the keys last fetched for one more time-to-live, then drops them. */
    @Test
    void failedRefreshKeepsTheLastKeysForOneMoreTimeToLive() throws Exception {
        PublicJsonWebKey key = TestCardSigner.generateKey("ES256", "kid");
        JwksFetcher fetcher = mock(JwksFetcher.class);
        when(fetcher.fetch(GOOD)).thenReturn(TestCardSigner.jwks(key))
                .thenThrow(new JwksFetcher.JwksFetchException("HTTP status 503"));
        TrustedKeyService service = service(config(List.of(GOOD), 300), fetcher);
        AtomicLong now = new AtomicLong();
        service.clock = now::get;

        assertEquals(1, service.keys("kid", null).size());
        long epoch = service.epoch();

        // Expired once: the refresh fails, the keys are kept and the epoch does not change.
        now.addAndGet(TimeUnit.SECONDS.toNanos(300));
        service.refreshExpired(Set.of());
        verify(fetcher, times(2)).fetch(GOOD);
        assertEquals(1, service.keys("kid", null).size());
        assertEquals(epoch, service.epoch());

        // Expired again, two time-to-lives after the last success: the keys are dropped.
        now.addAndGet(TimeUnit.SECONDS.toNanos(300));
        service.refreshExpired(Set.of());
        verify(fetcher, times(3)).fetch(GOOD);
        assertEquals(List.of(), service.keys("kid", null));
        assertNotEquals(epoch, service.epoch());
    }

    /** A key set that never loaded has no grace period. */
    @Test
    void keySetThatNeverLoadedContributesNoKeys() throws Exception {
        JwksFetcher fetcher = mock(JwksFetcher.class);
        when(fetcher.fetch(GOOD)).thenThrow(new JwksFetcher.JwksFetchException("HTTP status 503"));
        TrustedKeyService service = service(config(List.of(GOOD), 300), fetcher);

        assertEquals(List.of(), service.keys("kid", null));
    }

    /** Refreshing before a lookup touches the configured key sets and the named jkus only. */
    @Test
    void refreshExpiredLeavesUnrelatedJkusAlone() throws Exception {
        PublicJsonWebKey key = TestCardSigner.generateKey("ES256", "kid");
        String configured = "https://configured.example.com/jwks.json";
        JwksFetcher fetcher = mock(JwksFetcher.class);
        when(fetcher.fetch(anyString())).thenReturn(TestCardSigner.jwks(key));
        // A time-to-live of zero: every key set is always expired.
        TrustedKeyService service = service(config(List.of(configured), 0), fetcher);
        service.keys("kid", HOST + "/unrelated");
        verify(fetcher, times(1)).fetch(HOST + "/unrelated");

        service.refreshExpired(Set.of());
        service.refreshExpired(Set.of(HOST + "/never-seen"));

        verify(fetcher, times(1)).fetch(HOST + "/unrelated");
        verify(fetcher, never()).fetch(HOST + "/never-seen");
        verify(fetcher, times(3)).fetch(configured);

        service.refreshExpired(Set.of(HOST + "/unrelated"));
        verify(fetcher, times(2)).fetch(HOST + "/unrelated");
    }
}
