package io.apicurio.registry.agents.a2a.signature;

import org.jose4j.jwk.PublicJsonWebKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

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
        config.cacheTtlSeconds = ttlSeconds;
        config.cacheMaxSize = 100;
        config.validate();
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
