package io.apicurio.registry.agents.a2a.signature;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentCardSignatureConfigTest {

    private static AgentCardSignatureConfig config(String mode, List<String> algs) {
        AgentCardSignatureConfig config = new AgentCardSignatureConfig();
        config.modeValue = mode;
        config.allowedAlgs = algs;
        config.jwksUrls = Optional.empty();
        config.jkuAllowedHosts = Optional.empty();
        config.fetchTimeoutSeconds = 5;
        config.fetchMaxSizeBytes = 65536;
        config.cacheTtlSeconds = 300;
        config.cacheMaxSize = 1000;
        return config;
    }

    @Test
    void defaultsAreOffWithNoKeySource() {
        AgentCardSignatureConfig config = config("off", List.of("ES256", "EdDSA", "RS256", "PS256"));

        config.validate();

        assertEquals(AgentCardSignatureConfig.Mode.OFF, config.getMode());
        assertEquals(Set.of("ES256", "EdDSA", "RS256", "PS256"), config.getAllowedAlgorithms());
        assertFalse(config.isVerificationConfigured());
    }

    @ParameterizedTest
    @ValueSource(strings = { "none", "HS256", "es256" })
    void refusesAlgorithmsThatAreNotAsymmetricJwsAlgorithms(String alg) {
        AgentCardSignatureConfig config = config("off", List.of("ES256", alg));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, config::validate);

        assertTrue(error.getMessage().contains("'" + alg + "'"));
    }

    @Test
    void refusesAnUnknownMode() {
        AgentCardSignatureConfig config = config("strict", List.of("ES256"));

        assertThrows(IllegalArgumentException.class, config::validate);
    }

    @Test
    void parsesModesCaseInsensitively() {
        AgentCardSignatureConfig config = config(" Verify-If-Present ", List.of("ES256"));
        config.jwksUrls = Optional.of(List.of(" https://keys.example.com/jwks.json ", ""));

        config.validate();

        assertEquals(AgentCardSignatureConfig.Mode.VERIFY_IF_PRESENT, config.getMode());
        assertEquals(List.of("https://keys.example.com/jwks.json"), config.getJwksUrls());
        assertTrue(config.isVerificationConfigured());
    }

    @ParameterizedTest
    @ValueSource(strings = { "fetch.timeout.seconds", "fetch.max-size.bytes", "cache.ttl.seconds", "cache.max-size" })
    void refusesLimitsThatAreNotPositive(String property) {
        for (int value : new int[] { 0, -1 }) {
            AgentCardSignatureConfig config = config("off", List.of("ES256"));
            switch (property) {
                case "fetch.timeout.seconds" -> config.fetchTimeoutSeconds = value;
                case "fetch.max-size.bytes" -> config.fetchMaxSizeBytes = value;
                case "cache.ttl.seconds" -> config.cacheTtlSeconds = value;
                default -> config.cacheMaxSize = value;
            }

            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, config::validate);

            assertEquals("Invalid value for apicurio.a2a.signature-verification." + property + ": " + value
                    + ". Must be greater than 0", error.getMessage());
        }
    }

    /** Key set URLs are shown to anonymous discovery clients and logged, so they must hold no secret. */
    @ParameterizedTest
    @ValueSource(strings = { "https://user:secret@keys.example.com/jwks.json",
            "https://token@keys.example.com/jwks.json", "https://keys.example.com/jwks.json?token=secret",
            "https://keys.example.com/jwks.json?" })
    void refusesJwksUrlsWithUserInfoOrAQuery(String url) {
        AgentCardSignatureConfig config = config("off", List.of("ES256"));
        config.jwksUrls = Optional.of(List.of(url));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, config::validate);

        assertTrue(error.getMessage().contains("user information and query strings are not allowed"));
        assertFalse(error.getMessage().contains("secret"));
        assertFalse(error.getMessage().contains("token"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "keys.example.com/jwks.json", "https:///jwks.json", "https://keys example.com/" })
    void refusesJwksUrlsThatAreNotAbsoluteUrlsWithAHost(String url) {
        AgentCardSignatureConfig config = config("off", List.of("ES256"));
        config.jwksUrls = Optional.of(List.of(url));

        assertThrows(IllegalArgumentException.class, config::validate);
    }

    @Test
    void acceptsAJwksUrlWithAPortAndAFragment() {
        AgentCardSignatureConfig config = config("off", List.of("ES256"));
        config.jwksUrls = Optional.of(List.of("https://keys.example.com:8443/jwks.json#main"));

        config.validate();

        assertEquals(List.of("https://keys.example.com:8443/jwks.json#main"), config.getJwksUrls());
    }
}
