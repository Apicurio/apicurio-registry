package io.apicurio.registry.client.common.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PEM certificate and PKCS#8 private key loading shared by the HTTP adapters, so that all
 * adapters accept the same key algorithms (including EdDSA and ML-DSA).
 */
public final class PemSupport {

    /** Alias of the client key entry in key stores built by {@link #clientKeyStore}. */
    public static final String CLIENT_KEY_ALIAS = "client";

    private static final Pattern PEM_CERT_PATTERN = Pattern.compile(
            "-----BEGIN CERTIFICATE-----([A-Za-z0-9+/=\\s]++)-----END CERTIFICATE-----");

    private static final Pattern PKCS8_KEY_PATTERN = Pattern.compile(
            "-----BEGIN PRIVATE KEY-----([A-Za-z0-9+/=\\s]++)-----END PRIVATE KEY-----");

    // Tried in order when loading a PEM PKCS#8 key. Algorithms the running JVM does not provide
    // (e.g. ML-DSA before JDK 24) are skipped.
    private static final String[] KEY_ALGORITHMS = {"RSA", "EC", "EdDSA", "ML-DSA", "DSA"};

    private PemSupport() {
    }

    public static List<X509Certificate> parseCertificates(String pemContent) throws CertificateException {
        List<X509Certificate> certificates = new ArrayList<>();
        CertificateFactory cf = CertificateFactory.getInstance("X.509");

        Matcher matcher = PEM_CERT_PATTERN.matcher(pemContent);
        while (matcher.find()) {
            String base64Cert = matcher.group(1).replaceAll("\\s", "");
            byte[] certBytes = Base64.getDecoder().decode(base64Cert);
            certificates.add((X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certBytes)));
        }

        return certificates;
    }

    public static PrivateKey parsePrivateKey(String pemContent) {
        Matcher pkcs8Matcher = PKCS8_KEY_PATTERN.matcher(pemContent);
        if (pkcs8Matcher.find()) {
            String base64Key = pkcs8Matcher.group(1).replaceAll("\\s", "");
            PKCS8EncodedKeySpec keySpec = new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64Key));

            for (String algorithm : KEY_ALGORITHMS) {
                try {
                    return KeyFactory.getInstance(algorithm).generatePrivate(keySpec);
                } catch (Exception ignored) {
                    // Try next algorithm
                }
            }
            throw new IllegalArgumentException(
                    "Failed to parse PKCS#8 private key with any supported algorithm "
                    + String.join(", ", KEY_ALGORITHMS));
        }

        throw new IllegalArgumentException(
                "No valid PKCS#8 private key found. Expected '-----BEGIN PRIVATE KEY-----' format. " +
                "If your key is in a different format, convert it using: " +
                "openssl pkcs8 -topk8 -nocrypt -in your-key.pem -out your-key-pkcs8.pem");
    }

    /**
     * Builds an in-memory key store holding the client key under {@link #CLIENT_KEY_ALIAS},
     * protected with an empty password.
     */
    public static KeyStore clientKeyStore(String certContent, String keyContent)
            throws GeneralSecurityException, IOException {
        List<X509Certificate> certChain = parseCertificates(certContent);
        if (certChain.isEmpty()) {
            throw new IllegalArgumentException("No certificates found in PEM content");
        }

        PrivateKey privateKey = parsePrivateKey(keyContent);

        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(null, null);
        keyStore.setKeyEntry(CLIENT_KEY_ALIAS, privateKey, new char[0],
                certChain.toArray(new Certificate[0]));
        return keyStore;
    }

    /**
     * Reads a file, or a classpath resource when the path starts with {@code classpath:} or does
     * not exist on the file system.
     */
    public static String readFile(String path) throws IOException {
        boolean classpathOnly = path.startsWith("classpath:");
        if (classpathOnly || !Files.exists(Paths.get(path))) {
            String resourcePath = classpathOnly ? path.substring("classpath:".length()) : path;
            try (InputStream is = PemSupport.class.getClassLoader().getResourceAsStream(resourcePath)) {
                if (is != null) {
                    return new String(is.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            if (classpathOnly) {
                throw new IOException("Classpath resource not found: " + resourcePath);
            }
        }
        return Files.readString(Paths.get(path), StandardCharsets.UTF_8);
    }
}
