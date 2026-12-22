package io.apicurio.registry.agents.signature;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SignerIdentityTest {

    @Test
    void parsesTheKeySetUpToTheFirstSeparator() {
        SignerIdentity signer = SignerIdentity.parse("https://keys.example.com/jwks.json#key#1");

        assertEquals("https://keys.example.com/jwks.json", signer.keySet());
        assertEquals("key#1", signer.kid());
        assertEquals("https://keys.example.com/jwks.json#key#1", signer.id());
    }

    @Test
    void keySetIdDropsTheFragment() {
        assertEquals("https://keys.example.com/jwks.json",
                SignerIdentity.keySetId("https://keys.example.com/jwks.json#anything"));
        assertEquals("https://keys.example.com/jwks.json", SignerIdentity.keySetId("https://keys.example.com/jwks.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "key-1", "https://keys.example.com/jwks.json#", "#key-1", "ftp://keys.example.com/x#key-1",
            "keys.example.com/jwks.json#key-1", "https:///jwks.json#key-1", "https://bad host/#key-1" })
    void refusesAnythingButAKeySetUrlAndAKid(String value) {
        assertThrows(IllegalArgumentException.class, () -> SignerIdentity.parse(value));
    }

    @Test
    void refusesAKeySetIdContainingTheSeparator() {
        assertThrows(IllegalArgumentException.class, () -> new SignerIdentity("https://a.example/#x", "kid"));
    }
}
