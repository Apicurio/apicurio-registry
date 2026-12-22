package io.apicurio.registry.agents.a2a.signature;

import org.jose4j.jwk.PublicJsonWebKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentCardSignatureServiceTest {

    private static final String JKU = "https://keys.example.com/publisher-a/jwks.json";
    private static final String OTHER_JKU = "https://keys.example.com/publisher-b/jwks.json";

    static Map<String, Object> header(PublicJsonWebKey key, String jku) {
        return Map.of("alg", "ES256", "typ", "JOSE", "kid", key.getKeyId(), "jku", jku);
    }

    /**
     * The verified signers of a card refresh only the key sets its signatures name: an expired key set of
     * another publisher, however slow, is not fetched for it.
     */
    @Test
    void verifiedSignersDoNotRefreshTheKeySetsOfOtherCards() throws Exception {
        PublicJsonWebKey keyA = TestCardSigner.generateKey("ES256", "kid-a");
        PublicJsonWebKey keyB = TestCardSigner.generateKey("ES256", "kid-b");
        JwksFetcher fetcher = mock(JwksFetcher.class);
        when(fetcher.fetch(anyString())).thenReturn("{\"keys\":[]}");
        when(fetcher.fetch(JKU)).thenReturn(TestCardSigner.jwks(keyA));
        when(fetcher.fetch(OTHER_JKU)).thenReturn(TestCardSigner.jwks(keyB));
        // A time-to-live of zero: every key set is always expired.
        AgentCardSignatureConfig config = TrustedKeyServiceTest.config(List.of(), 0);
        AgentCardSignatureService service = new AgentCardSignatureService();
        service.config = config;
        service.trustedKeys = TrustedKeyServiceTest.service(config, fetcher);
        service.init();

        String cardA = TestCardSigner.sign(AgentCardSignatureVerifierTest.CARD, keyA, "ES256", header(keyA, JKU));
        String cardB = TestCardSigner.sign(AgentCardSignatureVerifierTest.CARD.replace("Weather", "Other"), keyB,
                "ES256", header(keyB, OTHER_JKU));
        assertEquals(List.of(OTHER_JKU + "#kid-b"), service.verifiedSigners(cardB));
        verify(fetcher, times(1)).fetch(OTHER_JKU);

        for (int i = 0; i < 3; i++) {
            service.verifiedSigners(AgentCardSignatureVerifierTest.CARD);
            assertEquals(List.of(JKU + "#kid-a"), service.verifiedSigners(cardA));
        }

        verify(fetcher, times(1)).fetch(OTHER_JKU);
    }
}
