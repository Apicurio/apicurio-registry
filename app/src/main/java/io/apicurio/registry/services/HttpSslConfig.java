package io.apicurio.registry.services;

import io.apicurio.common.apps.config.Info;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.quarkus.runtime.StartupEvent;

import static io.apicurio.common.apps.config.ConfigPropertyCategory.CATEGORY_HTTP;

@Singleton
public class HttpSslConfig {

    private static final Logger log = LoggerFactory.getLogger(HttpSslConfig.class);

    @ConfigProperty(name = "apicurio.http.ssl.protocols")
    @Info(category = CATEGORY_HTTP,
          description = "Comma-separated list of enabled SSL/TLS protocol versions "
                      + "(e.g. TLSv1.2,TLSv1.3) for the HTTPS endpoint, whether it is configured with "
                      + "quarkus.http.ssl.* or with the default Quarkus TLS configuration (quarkus.tls.*). "
                      + "When not set, the Quarkus defaults apply (TLSv1.3 only with quarkus.tls.*). "
                      + "Invalid values will cause TLS handshake failures at runtime.",
          availableSince = "3.3.1")
    Optional<String> sslProtocols;

    @ConfigProperty(name = "apicurio.http.ssl.cipher-suites")
    @Info(category = CATEGORY_HTTP,
          description = "Comma-separated list of enabled cipher suites "
                      + "(e.g. TLS_AES_256_GCM_SHA384,TLS_AES_128_GCM_SHA256) for the HTTPS endpoint, "
                      + "whether it is configured with quarkus.http.ssl.* or with the default Quarkus TLS "
                      + "configuration (quarkus.tls.*). When not set, the JVM/Quarkus defaults apply. "
                      + "Invalid values will cause TLS handshake failures at runtime.",
          availableSince = "3.3.1")
    Optional<String> sslCipherSuites;

    static final List<String> LEGACY_HTTPS_CERTIFICATE_PROPERTIES = List.of(
            "quarkus.http.ssl.certificate.key-store-file",
            "quarkus.http.ssl.certificate.files",
            "quarkus.http.ssl.certificate.key-files");

    static Optional<String> legacyHttpsCertificateProperty(Function<String, Optional<String>> config) {
        return LEGACY_HTTPS_CERTIFICATE_PROPERTIES.stream()
                .filter(name -> config.apply(name).filter(v -> !v.isBlank()).isPresent())
                .findFirst();
    }

    static final Set<String> HYBRID_PQ_NAMED_GROUPS = Set.of(
            "X25519MLKEM768", "SecP256r1MLKEM768", "SecP384r1MLKEM1024");

    static List<String> hybridPqNamedGroups(String[] namedGroups) {
        if (namedGroups == null) {
            return List.of();
        }
        return Arrays.stream(namedGroups)
                .filter(HYBRID_PQ_NAMED_GROUPS::contains)
                .toList();
    }

    void onStartup(@Observes StartupEvent event) {
        Config config = ConfigProvider.getConfig();
        legacyHttpsCertificateProperty(name -> config.getOptionalValue(name, String.class))
                .ifPresent(name -> log.info("HTTPS is configured with '{}'. Settings of the Quarkus TLS "
                        + "registry (quarkus.tls.*) do not apply to it. Configure the key store with "
                        + "quarkus.tls.key-store.* instead, as the operator does.", name));

        try {
            List<String> pqGroups = hybridPqNamedGroups(
                    SSLContext.getDefault().getDefaultSSLParameters().getNamedGroups());
            if (pqGroups.isEmpty()) {
                log.info("Post-quantum hybrid TLS key exchange is not enabled in this JVM. "
                        + "Run on a JDK that supports it (e.g. 25.0.5+ or 27+) and ensure "
                        + "'jdk.tls.namedGroups' includes X25519MLKEM768.");
            } else {
                log.info("Post-quantum hybrid TLS key exchange enabled: {}", pqGroups);
            }

            SSLParameters supported = SSLContext.getDefault().getSupportedSSLParameters();
            Set<String> supportedProtocols = Set.of(supported.getProtocols());
            Set<String> supportedCiphers = Set.of(supported.getCipherSuites());

            sslProtocols.ifPresent(protocols -> {
                Set<String> configured = Arrays.stream(protocols.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .collect(Collectors.toSet());
                configured.stream()
                        .filter(p -> !supportedProtocols.contains(p))
                        .forEach(p -> log.warn(
                                "Configured SSL protocol '{}' is not recognized by this JVM. "
                                + "This will likely cause TLS handshake failures.", p));
            });

            sslCipherSuites.ifPresent(ciphers -> {
                Set<String> configured = Arrays.stream(ciphers.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .collect(Collectors.toSet());
                configured.stream()
                        .filter(c -> !supportedCiphers.contains(c))
                        .forEach(c -> log.warn(
                                "Configured cipher suite '{}' is not recognized by this JVM. "
                                + "This will likely cause TLS handshake failures.", c));
            });
        } catch (NoSuchAlgorithmException e) {
            log.warn("Unable to validate SSL/TLS configuration: {}", e.getMessage());
        }
    }
}
