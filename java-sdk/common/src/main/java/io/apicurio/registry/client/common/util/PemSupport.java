package io.apicurio.registry.client.common.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PEM certificate and PKCS#8 private key loading shared by the HTTP adapters, so that all
 * adapters accept the same key algorithms (including EdDSA and ML-DSA).
 */
public final class PemSupport {

    private static final Logger LOGGER = Logger.getLogger(PemSupport.class.getName());

    private static final String CLASSPATH_PREFIX = "classpath:";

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
     * Reads a file, or a classpath resource when the path starts with {@code classpath:}. A missing
     * file is an error; there is no implicit classpath fallback.
     */
    public static String readFile(String path) throws IOException {
        if (path.startsWith(CLASSPATH_PREFIX)) {
            String resourcePath = path.substring(CLASSPATH_PREFIX.length());
            String content = readClasspathResource(resourcePath);
            if (content == null) {
                throw new IOException("Classpath resource not found: " + resourcePath);
            }
            return content;
        }
        return Files.readString(Paths.get(path), StandardCharsets.UTF_8);
    }

    /**
     * Like {@link #readFile}, but a relative path that does not exist on the file system is also
     * looked up on the classpath. This keeps the path resolution of Vert.x {@code PemKeyCertOptions}
     * for the Vert.x adapter, which used to resolve PEM paths through the Vert.x file resolver.
     * Absolute paths are never looked up on the classpath.
     */
    public static String readFileOrRelativeClasspathResource(String path) throws IOException {
        if (!path.startsWith(CLASSPATH_PREFIX)) {
            Path filePath = Paths.get(path);
            if (!filePath.isAbsolute() && !Files.exists(filePath)) {
                String content = readClasspathResource(path);
                if (content != null) {
                    LOGGER.log(Level.FINE, "PEM file {0} not found on the file system, loaded it from the classpath",
                            path);
                    return content;
                }
            }
        }
        return readFile(path);
    }

    private static String readClasspathResource(String resourcePath) throws IOException {
        try (InputStream is = PemSupport.class.getClassLoader().getResourceAsStream(resourcePath)) {
            return is == null ? null : new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
