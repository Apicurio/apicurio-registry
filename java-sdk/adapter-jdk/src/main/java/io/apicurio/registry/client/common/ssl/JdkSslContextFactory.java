package io.apicurio.registry.client.common.ssl;

import io.apicurio.registry.client.common.RegistryClientOptions;
import io.apicurio.registry.client.common.util.PemSupport;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Factory class for creating JDK SSLContext and SSLParameters from RegistryClientOptions.
 * Supports JKS, PKCS12, and PEM trust stores and client certificates for mTLS.
 */
public class JdkSslContextFactory {

    private static final Logger log = Logger.getLogger(JdkSslContextFactory.class.getName());

    private JdkSslContextFactory() {
        // Prevent instantiation
    }

    /**
     * Determines if SSL/TLS configuration is required based on the options.
     *
     * @param options the client options
     * @return true if SSL configuration is needed
     */
    public static boolean hasSslConfig(RegistryClientOptions options) {
        return options.getTrustStoreType() != RegistryClientOptions.TrustStoreType.NONE
                || options.getKeyStoreType() != RegistryClientOptions.KeyStoreType.NONE
                || options.isTrustAll()
                || !options.isVerifyHost();
    }

    /**
     * Creates an SSLContext configured with trust store and client certificate settings
     * from the provided options.
     *
     * @param options the client options containing SSL/TLS configuration
     * @return a configured SSLContext
     * @throws RuntimeException if SSL configuration fails
     */
    public static SSLContext createSslContext(RegistryClientOptions options) {
        try {
            TrustManager[] trustManagers = createTrustManagers(options);
            KeyManager[] keyManagers = createKeyManagers(options);

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(keyManagers, trustManagers, null);
            return sslContext;

        } catch (Exception e) {
            throw new RuntimeException("Failed to create SSL context: " + e.getMessage(), e);
        }
    }

    /**
     * Creates SSLParameters configured with hostname verification settings.
     *
     * @param options the client options
     * @return configured SSLParameters
     */
    public static SSLParameters createSslParameters(RegistryClientOptions options) {
        SSLParameters params = new SSLParameters();
        if (options.isVerifyHost()) {
            params.setEndpointIdentificationAlgorithm("HTTPS");
        } else {
            params.setEndpointIdentificationAlgorithm(null);
        }
        return params;
    }

    private static TrustManager[] createTrustManagers(RegistryClientOptions options) throws Exception {
        if (options.isTrustAll()) {
            log.warning("Using trust-all TrustManager. This should only be used in development environments.");
            return new TrustManager[]{new TrustAllTrustManager()};
        }

        if (options.getTrustStoreType() == RegistryClientOptions.TrustStoreType.NONE) {
            return null; // Use default JVM trust store
        }

        KeyStore trustStore = loadTrustStore(options);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        return tmf.getTrustManagers();
    }

    private static KeyStore loadTrustStore(RegistryClientOptions options) throws Exception {
        switch (options.getTrustStoreType()) {
            case JKS:
                return loadKeyStore("JKS", options.getTrustStorePath(), options.getTrustStorePassword());
            case PKCS12:
                return loadKeyStore("PKCS12", options.getTrustStorePath(), options.getTrustStorePassword());
            case PEM:
                return loadPemTrustStore(options);
            default:
                return null;
        }
    }

    private static KeyStore loadKeyStore(String type, String path, String password) throws Exception {
        KeyStore keyStore = KeyStore.getInstance(type);
        char[] passwordChars = password != null ? password.toCharArray() : null;

        try (InputStream is = openResource(path)) {
            keyStore.load(is, passwordChars);
        }
        return keyStore;
    }

    private static KeyStore loadPemTrustStore(RegistryClientOptions options) throws Exception {
        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);

        List<X509Certificate> certificates = new ArrayList<>();

        if (options.getPemCertContent() != null) {
            certificates.addAll(PemSupport.parseCertificates(options.getPemCertContent()));
        } else if (options.getPemCertPaths() != null) {
            for (String path : options.getPemCertPaths()) {
                String content = PemSupport.readFile(path);
                certificates.addAll(PemSupport.parseCertificates(content));
            }
        }

        int index = 0;
        for (X509Certificate cert : certificates) {
            trustStore.setCertificateEntry("cert-" + index++, cert);
        }

        return trustStore;
    }

    private static KeyManager[] createKeyManagers(RegistryClientOptions options) throws Exception {
        if (options.getKeyStoreType() == RegistryClientOptions.KeyStoreType.NONE) {
            return null;
        }

        KeyStore keyStore = loadClientKeyStore(options);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, options.getKeyStorePassword() != null
                ? options.getKeyStorePassword().toCharArray()
                : new char[0]);
        return kmf.getKeyManagers();
    }

    private static KeyStore loadClientKeyStore(RegistryClientOptions options) throws Exception {
        switch (options.getKeyStoreType()) {
            case JKS:
                return loadKeyStore("JKS", options.getKeyStorePath(), options.getKeyStorePassword());
            case PKCS12:
                return loadKeyStore("PKCS12", options.getKeyStorePath(), options.getKeyStorePassword());
            case PEM:
                return loadPemClientKeyStore(options);
            default:
                return null;
        }
    }

    private static KeyStore loadPemClientKeyStore(RegistryClientOptions options) throws Exception {
        String certContent;
        String keyContent;

        if (options.getPemClientCertContent() != null && options.getPemClientKeyContent() != null) {
            certContent = options.getPemClientCertContent();
            keyContent = options.getPemClientKeyContent();
        } else {
            certContent = PemSupport.readFile(options.getPemClientCertPath());
            keyContent = PemSupport.readFile(options.getPemClientKeyPath());
        }

        return PemSupport.clientKeyStore(certContent, keyContent);
    }

    private static InputStream openResource(String path) throws IOException {
        if (path.startsWith("classpath:")) {
            String resourcePath = path.substring("classpath:".length());
            InputStream is = JdkSslContextFactory.class.getClassLoader().getResourceAsStream(resourcePath);
            if (is == null) {
                throw new IOException("Classpath resource not found: " + resourcePath);
            }
            return is;
        }
        return new FileInputStream(path);
    }

    /**
     * A TrustManager that trusts all certificates. FOR DEVELOPMENT USE ONLY.
     */
    private static class TrustAllTrustManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            // Trust all
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // Trust all
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
