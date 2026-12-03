package io.apicurio.registry.services;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HttpSslConfigTest {

    @Test
    void detectsHybridGroupsInJvmOrder() {
        String[] groups = { "SecP384r1MLKEM1024", "x25519", "X25519MLKEM768", "secp256r1" };

        assertEquals(List.of("SecP384r1MLKEM1024", "X25519MLKEM768"),
                HttpSslConfig.hybridPqNamedGroups(groups));
    }

    @Test
    void returnsEmptyForClassicalOnlyGroups() {
        String[] groups = { "x25519", "secp256r1", "secp384r1", "ffdhe2048" };

        assertEquals(List.of(), HttpSslConfig.hybridPqNamedGroups(groups));
    }

    @Test
    void returnsEmptyForNullGroups() {
        assertEquals(List.of(), HttpSslConfig.hybridPqNamedGroups(null));
    }
}
