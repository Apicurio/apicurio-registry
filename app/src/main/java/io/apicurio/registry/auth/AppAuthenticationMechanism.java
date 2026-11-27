/*
 * Copyright 2021 Red Hat
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.apicurio.registry.auth;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.quarkus.vertx.http.runtime.security.BasicAuthenticationMechanism;
import io.quarkus.vertx.http.runtime.security.FormAuthenticationMechanism;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.quarkus.arc.Unremovable;
import io.quarkus.oidc.runtime.OidcAuthenticationMechanism;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.quarkus.vertx.http.runtime.security.HttpCredentialTransport;
import io.smallrye.jwt.auth.principal.DefaultJWTParser;
import io.smallrye.mutiny.Uni;
import io.vertx.core.MultiMap;
import io.vertx.ext.web.RoutingContext;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import io.apicurio.registry.logging.audit.AuditLogService;
import org.apache.commons.lang3.tuple.Pair;
import org.eclipse.microprofile.faulttolerance.Retry;
import org.slf4j.Logger;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Alternative
@Priority(1)
@ApplicationScoped
@Unremovable
public class AppAuthenticationMechanism implements HttpAuthenticationMechanism {

    @Inject
    AuthConfig authConfig;

    @Inject
    Instance<BasicAuthenticationMechanism> basicAuthenticationMechanism;

    @Inject
    Instance<FormAuthenticationMechanism> formAuthenticationMechanism;

    @Inject
    OidcAuthenticationMechanism oidcAuthenticationMechanism;

    @Inject
    ProxyHeaderAuthenticationMechanism proxyHeaderAuthenticationMechanism;

    @Inject
    AuditLogService auditLog;

    public static final String MECH_BASIC = "basic";
    public static final String MECH_FORM = "form";
    public static final String MECH_PROXY_HEADER = "proxy-header";
    public static final String MECH_OIDC = "oidc";
    public static final String MECH_KUBERNETES = "kubernetes";

    @Inject
    Logger log;

    @Inject
    WebClient webClient;

    @Inject
    DefaultJWTParser jwtParser;

    @Inject
    Instance<KubernetesClient> kubernetesClient;

    @Inject
    TokenReviewClient tokenReviewClient;

    private List<AuthenticationStrategy> authChain;

    @PostConstruct
    public void init() {
        authChain = buildAuthChain();
        if (authChain.isEmpty()) {
            log.info("Authentication chain: [none] (no mechanisms enabled)");
        } else {
            log.info("Authentication chain: {}",
                    authChain.stream().map(AuthenticationStrategy::name)
                            .collect(Collectors.joining(" -> ")));
        }
    }

    /**
     * Builds the ordered authentication chain from the configured mechanism priority list.
     * Each mechanism name in {@code apicurio.authn.mechanism.priority} is resolved to a
     * strategy factory. Only mechanisms that are both listed in the priority and enabled via
     * their respective config property are included. Unknown names are logged as warnings and
     * skipped; disabled mechanisms are silently omitted.
     *
     * @return an unmodifiable, ordered list of enabled authentication strategies
     */
    List<AuthenticationStrategy> buildAuthChain() {
        if (authConfig.oidcAuthEnabled && authConfig.kubernetesAuthEnabled) {
            throw new IllegalStateException(
                    "Cannot enable both OIDC and Kubernetes authentication simultaneously. "
                            + "Both use Bearer tokens and would conflict.");
        }

        Map<String, Supplier<AuthenticationStrategy>> strategyFactories = strategyFactories();

        List<AuthenticationStrategy> chain = new ArrayList<>();
        List<String> priorityList = authConfig.getMechanismPriorityList();
        Set<String> prioritySet = new HashSet<>(priorityList);

        warnEnabledMechanismsMissingFromPriority(prioritySet);

        log.debug("Mechanism priority list: {}", priorityList);
        for (String name : priorityList) {
            Supplier<AuthenticationStrategy> factory = strategyFactories.get(name);
            if (factory == null) {
                log.warn("Unknown authentication mechanism name in priority list: '{}'. "
                        + "Valid values are: basic, form, proxy-header, oidc, kubernetes", name);
                continue;
            }
            AuthenticationStrategy strategy = factory.get();
            if (strategy != null) {
                chain.add(strategy);
            } else {
                log.debug("Mechanism '{}' is in priority list but not enabled, skipping.",
                        name);
            }
        }
        return Collections.unmodifiableList(chain);
    }

    private Map<String, Supplier<AuthenticationStrategy>> strategyFactories() {
        Map<String, Supplier<AuthenticationStrategy>> strategyFactories = new LinkedHashMap<>();
        strategyFactories.put(MECH_BASIC, () -> authConfig.isBasicAuthEnabled() && basicAuthenticationMechanism.isResolvable()
                ? new DelegatingAuthenticationStrategy(MECH_BASIC, basicAuthenticationMechanism.get())
                : null);
        strategyFactories.put(MECH_FORM, () -> {
            if (!authConfig.isFormAuthEnabled()) {
                return null;
            }
            if (!formAuthenticationMechanism.isResolvable()) {
                log.warn("Form auth is enabled but no FormAuthenticationMechanism is available. "
                        + "A Quarkus identity provider (e.g. quarkus.security.users.embedded.* "
                        + "or a JDBC/LDAP realm) must be configured.");
                return null;
            }
            return new DelegatingAuthenticationStrategy(MECH_FORM, formAuthenticationMechanism.get());
        });
        strategyFactories.put(MECH_PROXY_HEADER, () -> authConfig.isProxyHeaderAuthEnabled()
                ? new DelegatingAuthenticationStrategy(MECH_PROXY_HEADER,
                        proxyHeaderAuthenticationMechanism)
                : null);
        strategyFactories.put(MECH_OIDC, () -> {
            if (!authConfig.isOidcAuthEnabled()) {
                return null;
            }
            return new OidcAuthenticationStrategy(oidcAuthenticationMechanism, authConfig,
                    auditLog, webClient, log, this);
        });
        strategyFactories.put(MECH_KUBERNETES, () -> {
            if (!authConfig.isKubernetesAuthEnabled()) {
                return null;
            }
            if (!kubernetesClient.isResolvable()) {
                log.warn("Kubernetes auth enabled but no KubernetesClient available. "
                        + "The quarkus-kubernetes-client extension must be on the classpath "
                        + "and the application must be running in a Kubernetes cluster.");
                return null;
            }
            return new KubernetesAuthenticationStrategy(tokenReviewClient, authConfig, log);
        });
        return strategyFactories;
    }

    private void warnEnabledMechanismsMissingFromPriority(Set<String> prioritySet) {
        if (authConfig.isBasicAuthEnabled() && !prioritySet.contains(MECH_BASIC)) {
            log.warn("Basic auth is enabled but '{}' is missing from apicurio.authn.mechanism.priority.", MECH_BASIC);
        }
        if (authConfig.isFormAuthEnabled() && !prioritySet.contains(MECH_FORM)) {
            log.warn("Form auth is enabled but '{}' is missing from apicurio.authn.mechanism.priority. This will result in a silent lockout.", MECH_FORM);
        }
        if (authConfig.isProxyHeaderAuthEnabled() && !prioritySet.contains(MECH_PROXY_HEADER)) {
            log.warn("Proxy header auth is enabled but '{}' is missing from apicurio.authn.mechanism.priority.", MECH_PROXY_HEADER);
        }
        if (authConfig.isOidcAuthEnabled() && !prioritySet.contains(MECH_OIDC)) {
            log.warn("OIDC auth is enabled but '{}' is missing from apicurio.authn.mechanism.priority.", MECH_OIDC);
        }
        if (authConfig.isKubernetesAuthEnabled() && !prioritySet.contains(MECH_KUBERNETES)) {
            log.warn("Kubernetes auth is enabled but '{}' is missing from apicurio.authn.mechanism.priority.", MECH_KUBERNETES);
        }
    }

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext context,
            IdentityProviderManager identityProviderManager) {
        Uni<SecurityIdentity> chain = Uni.createFrom().nullItem();
        for (AuthenticationStrategy strategy : authChain) {
            chain = chain.onItem().ifNull()
                    .switchTo(() -> strategy.authenticate(context, identityProviderManager));
        }
        return chain;
    }

    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        if (authChain.isEmpty()) {
            return Uni.createFrom().nullItem();
        }
        return authChain.get(authChain.size() - 1).getChallenge(context);
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        Set<Class<? extends AuthenticationRequest>> credentialTypes = new HashSet<>();
        for (AuthenticationStrategy strategy : authChain) {
            credentialTypes.addAll(strategy.getCredentialTypes());
        }
        return credentialTypes;
    }

    @Override
    public Uni<HttpCredentialTransport> getCredentialTransport(RoutingContext context) {
        if (authChain.isEmpty()) {
            return Uni.createFrom().nullItem();
        }
        return authChain.get(authChain.size() - 1).getCredentialTransport(context);
    }

    /**
     * Obtains an access token using client credentials grant. This method is hosted on this CDI
     * bean (rather than on {@link OidcAuthenticationStrategy}) so that the MicroProfile
     * {@link Retry} interceptor is applied.
     *
     * <p>This method performs only the HTTP token request. Cache insertion is handled
     * atomically by the caller via {@code ConcurrentHashMap.compute()}.
     *
     * @param clientCredentials the client ID and secret
     * @param oidcTokenUrl the token endpoint URL (computed by the OIDC strategy at init)
     * @return the fetched token wrapped with its computed expiration
     */
    private static final int TOKEN_FETCH_MAX_RETRIES = 4;
    private static final long TOKEN_FETCH_RETRY_DELAY_SECONDS = 1L;

    @Retry(retryOn = OidcAuthException.class, maxRetries = TOKEN_FETCH_MAX_RETRIES,
            delay = TOKEN_FETCH_RETRY_DELAY_SECONDS, delayUnit = ChronoUnit.SECONDS)
    public WrappedValue<String> getAccessToken(Pair<String, String> clientCredentials,
            String oidcTokenUrl) {
        String clientId = clientCredentials.getLeft();
        String clientSecret = clientCredentials.getRight();

        String scopeForClient = authConfig.getScopeForClient(clientId);

        MultiMap form = MultiMap.caseInsensitiveMultiMap()
                .add("grant_type", "client_credentials")
                .add("client_id", clientId)
                .add("client_secret", clientSecret);
        if (scopeForClient != null) {
            form.add("scope", scopeForClient);
        }

        long attemptTimeoutMs = authConfig.getTokenFetchAttemptTimeoutMillis(
                TOKEN_FETCH_MAX_RETRIES, TOKEN_FETCH_RETRY_DELAY_SECONDS * 1_000L);

        try {
            var response = webClient.postAbs(oidcTokenUrl)
                    .timeout(attemptTimeoutMs)
                    .sendForm(form)
                    .toCompletionStage()
                    .toCompletableFuture()
                    .get(attemptTimeoutMs, TimeUnit.MILLISECONDS);

            int statusCode = response.statusCode();
            if (statusCode == 401) {
                throw new UnauthorizedException("OIDC token request returned 401");
            } else if (statusCode == 403) {
                throw new ForbiddenException("OIDC token request returned 403");
            } else if (statusCode < 200 || statusCode >= 300) {
                throw new OidcAuthException(
                        "OIDC token request failed with status " + statusCode);
            }

            JsonObject json = response.bodyAsJsonObject();
            String jwtToken = json.getString("access_token");
            return new WrappedValue<>(
                    OidcAuthenticationStrategy.getAccessTokenExpiration(jwtToken,
                            authConfig, jwtParser, log),
                    Instant.now(), jwtToken);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OidcAuthException("OIDC token request interrupted", e);
        } catch (TimeoutException e) {
            throw new OidcAuthException(
                    "OIDC token request timed out after " + attemptTimeoutMs + " ms", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof UnauthorizedException ue) {
                throw ue;
            }
            if (cause instanceof ForbiddenException fe) {
                throw fe;
            }
            throw new OidcAuthException("Failed to obtain access token", cause);
        } catch (UnauthorizedException | ForbiddenException ex) {
            throw ex;
        } catch (RuntimeException e) {
            throw new OidcAuthException("Failed to obtain access token", e);
        }
    }
}
