package io.apicurio.registry.client.common;

import com.microsoft.kiota.RequestAdapter;
import io.apicurio.registry.client.common.auth.VertXAuthFactory;
import io.apicurio.registry.client.common.util.PemSupport;
import io.kiota.http.vertx.VertXRequestAdapter;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.net.JksOptions;
import io.vertx.core.net.KeyCertOptions;
import io.vertx.core.net.PemTrustOptions;
import io.vertx.core.net.PfxOptions;
import io.vertx.core.net.ProxyOptions;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import io.vertx.ext.web.client.WebClientSession;

import javax.net.ssl.KeyManagerFactory;
import java.lang.annotation.Annotation;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Factory class for creating Vert.x-based RequestAdapter instances.
 *
 * <p>This class is isolated from the main RegistryClientRequestAdapterFactory to ensure
 * that Vert.x classes are only loaded when the Vert.x adapter is explicitly selected.
 * This prevents NoClassDefFoundError when using the JDK adapter without Vert.x on the classpath.</p>
 */
public final class VertxAdapterFactory {

    private static final Logger log = Logger.getLogger(VertxAdapterFactory.class.getName());

    private VertxAdapterFactory() {
        // Prevent instantiation
    }

    /**
     * Creates a Vert.x-based RequestAdapter configured with authentication, SSL/TLS, and other settings
     * from the provided options.
     *
     * @param options the configuration options
     * @return a fully configured Vert.x RequestAdapter
     * @throws IllegalArgumentException if options are invalid or authentication type is unsupported
     */
    public static RequestAdapter createAdapter(RegistryClientOptions options) {
        Vertx vertxToUse = getVertx(options);
        WebClientOptions webClientOptions = buildWebClientOptions(options);

        WebClient webClient;
        switch (options.getAuthType()) {
            case ANONYMOUS:
                webClient = createVertxAnonymous(vertxToUse, webClientOptions);
                break;
            case BASIC:
                webClient = createVertxBasicAuth(options.getUsername(), options.getPassword(), vertxToUse, webClientOptions);
                break;
            case OAUTH2:
                webClient = createVertxOAuth2(options.getTokenEndpoint(), options.getClientId(),
                        options.getClientSecret(), options.getScope(), vertxToUse, webClientOptions);
                break;
            case BEARER:
                webClient = VertXAuthFactory.buildBearerAuthWebClient(vertxToUse, webClientOptions,
                        options.getBearerToken());
                break;
            case CUSTOM_WEBCLIENT:
                webClient = createVertxCustomWebClient(options);
                break;
            default:
                throw new IllegalArgumentException("Unsupported authentication type: " + options.getAuthType());
        }

        // Skip a client that already is a WebClientSession (basic auth, or such a custom client):
        // Vert.x throws if a second session interceptor is added.
        if (options.isCookiesEnabled() && !(webClient instanceof WebClientSession)) {
            webClient = WebClientSession.create(webClient);
        }

        // Added last, so that headers contributed by the auth clients above are logged too. With
        // CUSTOM_WEBCLIENT the client belongs to the caller and may be shared, and Vert.x has no
        // way to remove an interceptor again, so this permanently changes that client. Enabling
        // HTTP logging is opt-in and RegistryClientOptions.enableHttpLogging() documents it.
        if (options.isHttpLoggingEnabled()) {
            HttpLoggingInterceptor.install(webClient);
        }

        return new VertXRequestAdapter(webClient);
    }

    private static Vertx getVertxFromCDI(String CDIClassName, String InstanceClassName) {
        try {
            var CDIClass = Class.forName(CDIClassName);
            var instanceClass = Class.forName(InstanceClassName);
            var CDI = CDIClass.getMethod("current").invoke(null);
            var vertxInstance = CDIClass.getMethod("select", Class.class, Annotation[].class).invoke(CDI, Vertx.class, new Annotation[]{});
            return (Vertx) instanceClass.getMethod("get").invoke(vertxInstance);
        } catch (Throwable t) {
            log.log(Level.FINE, "Attempt to retrieve a Vertx instance from CDI failed: "
                    + t.getClass().getCanonicalName() + ": " + t.getMessage());
            return null;
        }
    }

    private static Vertx getVertx(RegistryClientOptions options) {
        Vertx vertx = options.getVertx();
        if (vertx != null) {
            return vertx;
        }

        vertx = getVertxFromCDI("jakarta.enterprise.inject.spi.CDI", "jakarta.enterprise.inject.Instance");
        if (vertx == null) {
            vertx = getVertxFromCDI("javax.enterprise.inject.spi.CDI", "javax.enterprise.inject.Instance");
        }
        if (vertx != null) {
            log.log(Level.FINE, "Successfully retrieved a Vertx instance from CDI.");
            return vertx;
        }

        return DefaultVertxInstance.get();
    }

    private static WebClient createVertxAnonymous(Vertx vertx, WebClientOptions webClientOptions) {
        return webClientOptions == null ? WebClient.create(vertx) : WebClient.create(vertx, webClientOptions);
    }

    private static WebClient createVertxBasicAuth(String username, String password, Vertx vertx, WebClientOptions webClientOptions) {
        return VertXAuthFactory.buildSimpleAuthWebClient(vertx, webClientOptions, username, password);
    }

    private static WebClient createVertxOAuth2(String tokenEndpoint,
                                                     String clientId, String clientSecret, String scope, Vertx vertx, WebClientOptions webClientOptions) {
        return VertXAuthFactory.buildOIDCWebClient(vertx, webClientOptions, tokenEndpoint, clientId, clientSecret, scope);
    }

    private static WebClient createVertxCustomWebClient(RegistryClientOptions options) {
        WebClient webClient = options.getWebClient();
        if (webClient == null) {
            throw new IllegalArgumentException("WebClient cannot be null");
        }
        return webClient;
    }

    private static WebClientOptions buildWebClientOptions(RegistryClientOptions options) {
        boolean hasSslConfig = options.getTrustStoreType() != RegistryClientOptions.TrustStoreType.NONE
                || options.getKeyStoreType() != RegistryClientOptions.KeyStoreType.NONE
                || options.isTrustAll()
                || !options.isVerifyHost();

        boolean hasProxyConfig = options.getProxyHost() != null;

        boolean hasTimeoutConfig = options.getConnectTimeoutMs() >= 0
                || options.getReadIdleTimeoutMs() >= 0;

        if (!hasSslConfig && !hasProxyConfig && !hasTimeoutConfig) {
            return null;
        }

        WebClientOptions webClientOptions = new WebClientOptions();

        if (options.getConnectTimeoutMs() >= 0) {
            webClientOptions.setConnectTimeout((int) options.getConnectTimeoutMs());
        }

        if (options.getReadIdleTimeoutMs() >= 0) {
            // Vert.x readIdleTimeout is expressed in seconds; round up so sub-second
            // values cannot silently become 0 ("no timeout").
            int readIdleSeconds = (int) ((options.getReadIdleTimeoutMs() + 999) / 1000);
            webClientOptions.setReadIdleTimeout(readIdleSeconds);
        }

        if (hasSslConfig) {
            webClientOptions.setSsl(true);
        }

        if (options.isTrustAll()) {
            webClientOptions.setTrustAll(true);
        }

        webClientOptions.setVerifyHost(options.isVerifyHost());

        configureTrustOptions(options, webClientOptions);

        configureKeyCertOptions(options, webClientOptions);

        if (hasProxyConfig) {
            webClientOptions.setProxyOptions(buildProxyOptions(options));
        }

        return webClientOptions;
    }

    private static void configureTrustOptions(RegistryClientOptions options, WebClientOptions webClientOptions) {
        switch (options.getTrustStoreType()) {
            case JKS:
                JksOptions jksOptions = new JksOptions()
                        .setPath(options.getTrustStorePath())
                        .setPassword(options.getTrustStorePassword());
                webClientOptions.setTrustOptions(jksOptions);
                break;
            case PKCS12:
                PfxOptions pfxOptions = new PfxOptions()
                        .setPath(options.getTrustStorePath())
                        .setPassword(options.getTrustStorePassword());
                webClientOptions.setTrustOptions(pfxOptions);
                break;
            case PEM:
                PemTrustOptions pemOptions = new PemTrustOptions();
                if (options.getPemCertContent() != null) {
                    Buffer certBuffer = Buffer.buffer(options.getPemCertContent());
                    pemOptions.addCertValue(certBuffer);
                } else if (options.getPemCertPaths() != null) {
                    for (String certPath : options.getPemCertPaths()) {
                        pemOptions.addCertPath(certPath);
                    }
                }
                webClientOptions.setTrustOptions(pemOptions);
                break;
            case NONE:
                break;
        }
    }

    private static void configureKeyCertOptions(RegistryClientOptions options, WebClientOptions webClientOptions) {
        switch (options.getKeyStoreType()) {
            case JKS:
                JksOptions jksKeyStoreOptions = new JksOptions()
                        .setPath(options.getKeyStorePath())
                        .setPassword(options.getKeyStorePassword());
                webClientOptions.setKeyCertOptions(jksKeyStoreOptions);
                break;
            case PKCS12:
                PfxOptions pfxKeyStoreOptions = new PfxOptions()
                        .setPath(options.getKeyStorePath())
                        .setPassword(options.getKeyStorePassword());
                webClientOptions.setKeyCertOptions(pfxKeyStoreOptions);
                break;
            case PEM:
                webClientOptions.setKeyCertOptions(pemKeyCertOptions(options));
                break;
            case NONE:
                break;
        }
    }

    /**
     * Loads the PEM client certificate and key with {@link PemSupport} rather than Vert.x
     * {@code PemKeyCertOptions}, which only accepts RSA and EC keys, so that EdDSA and ML-DSA client
     * keys work with this adapter too.
     */
    static KeyCertOptions pemKeyCertOptions(RegistryClientOptions options) {
        try {
            String certContent;
            String keyContent;
            if (options.getPemClientCertContent() != null && options.getPemClientKeyContent() != null) {
                certContent = options.getPemClientCertContent();
                keyContent = options.getPemClientKeyContent();
            } else {
                certContent = PemSupport.readFileOrRelativeClasspathResource(options.getPemClientCertPath());
                keyContent = PemSupport.readFileOrRelativeClasspathResource(options.getPemClientKeyPath());
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(PemSupport.clientKeyStore(certContent, keyContent), new char[0]);
            return KeyCertOptions.wrap(kmf);
        } catch (Exception e) {
            throw new RuntimeException("Failed to load PEM client certificate: " + e.getMessage(), e);
        }
    }

    private static ProxyOptions buildProxyOptions(RegistryClientOptions options) {
        ProxyOptions proxyOptions = new ProxyOptions()
                .setHost(options.getProxyHost())
                .setPort(options.getProxyPort());

        if (options.getProxyUsername() != null && !options.getProxyUsername().isEmpty()) {
            proxyOptions.setUsername(options.getProxyUsername());
            if (options.getProxyPassword() != null) {
                proxyOptions.setPassword(options.getProxyPassword());
            }
        }

        return proxyOptions;
    }
}
