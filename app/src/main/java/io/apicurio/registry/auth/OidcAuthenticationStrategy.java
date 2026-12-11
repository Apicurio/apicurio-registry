/*
 * Copyright 2025 Red Hat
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

import io.apicurio.registry.logging.audit.AuditHttpRequestContext;
import io.apicurio.registry.logging.audit.AuditHttpRequestInfo;
import io.apicurio.registry.logging.audit.AuditLogService;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.quarkus.oidc.runtime.OidcAuthenticationMechanism;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpCredentialTransport;
import io.quarkus.vertx.http.runtime.security.QuarkusHttpUser;
import io.smallrye.jwt.auth.principal.DefaultJWTParser;
import io.smallrye.jwt.auth.principal.ParseException;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.core.MultiMap;
import io.vertx.ext.web.RoutingContext;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.slf4j.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;

/**
 * Authentication strategy that encapsulates the full OIDC authentication flow, including audit
 * logging, client credentials grant, and password grant authentication.
 */
public class OidcAuthenticationStrategy implements AuthenticationStrategy {

    // Cached auth failures expire after 60 seconds so the system retries quickly
    // when the OIDC server recovers. This is deliberately shorter than the success
    // token TTL (accessTokenExpiration, default 10 minutes).
    //
    // Why not @CircuitBreaker? The circuit breaker annotation operates per-method,
    // not per-key. A single bad client would open the circuit for all clients,
    // denying service to valid credentials. The manual per-key TTL isolates
    // failures: only the offending credentials hash is blocked, and only for
    // FAILURE_CACHE_TTL seconds.
    static final Duration FAILURE_CACHE_TTL = Duration.ofSeconds(
            AuthConfig.DEFAULT_FAILURE_CACHE_TTL_SECONDS);

    private final OidcAuthenticationMechanism oidcAuthenticationMechanism;
    private final AuthConfig authConfig;
    private final AuditLogService auditLog;
    private final WebClient webClient;
    private final Logger log;
    private final AppAuthenticationMechanism parent;

    // Package-private for test access
    final ConcurrentHashMap<String, CompletableFuture<WrappedValue<String>>> cachedAccessTokens;
    final ConcurrentHashMap<String, WrappedValue<RuntimeException>> cachedAuthFailures;
    private final String oidcTokenUrl;

    /**
     * Creates a new OIDC authentication strategy.
     *
     * @param oidcAuthenticationMechanism the Quarkus OIDC mechanism to delegate to
     * @param authConfig authentication configuration
     * @param auditLog audit logging service
     * @param webClient HTTP client for token requests
     * @param log logger
     * @param parent the parent CDI bean (hosts {@code getAccessToken} for @Retry support)
     */
    public OidcAuthenticationStrategy(OidcAuthenticationMechanism oidcAuthenticationMechanism,
            AuthConfig authConfig, AuditLogService auditLog, WebClient webClient,
            Logger log, AppAuthenticationMechanism parent) {
        this.oidcAuthenticationMechanism = oidcAuthenticationMechanism;
        this.authConfig = authConfig;
        this.auditLog = auditLog;
        this.webClient = webClient;
        this.log = log;
        this.parent = parent;

        this.cachedAccessTokens = new ConcurrentHashMap<>();
        this.cachedAuthFailures = new ConcurrentHashMap<>();

        String tokenUrl;
        if (authConfig.oidcTokenPath.startsWith("http")) {
            tokenUrl = authConfig.oidcTokenPath;
        } else {
            tokenUrl = authConfig.authServerUrl + authConfig.oidcTokenPath;
            while (tokenUrl.endsWith("/")) {
                tokenUrl = tokenUrl.substring(0, tokenUrl.length() - 1);
            }
        }
        this.oidcTokenUrl = tokenUrl;
    }

    @Override
    public String name() {
        return "oidc";
    }

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext context,
            IdentityProviderManager identityProviderManager) {
        setAuditLogger(context);
        if (authConfig.basicClientCredentialsAuthEnabled.get()) {
            final Pair<String, String> clientCredentials = CredentialsHelper
                    .extractCredentialsFromContext(context);
            if (null != clientCredentials) {
                // The client-credentials path blocks in join() while the token is fetched or
                // while it waits on an in-flight fetch, and this mechanism runs on the Vert.x
                // event loop thread. Offload it to the worker pool, as
                // KubernetesAuthenticationStrategy does, so the event loop is never blocked.
                return Uni.createFrom().deferred(() -> {
                    try {
                        return authenticateWithClientCredentials(clientCredentials, context,
                                identityProviderManager);
                    } catch (OidcAuthException | UnauthorizedException ex) {
                        log.warn(String.format(
                                "Exception trying to get an access token with client credentials with client id: %s",
                                clientCredentials.getLeft()), ex);
                        return oidcAuthenticationMechanism.authenticate(context,
                                identityProviderManager);
                    }
                }).runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
            } else {
                return customAuthentication(context, identityProviderManager);
            }
        } else {
            return customAuthentication(context, identityProviderManager);
        }
    }

    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        return oidcAuthenticationMechanism.getChallenge(context);
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        return oidcAuthenticationMechanism.getCredentialTypes();
    }

    @Override
    public Uni<HttpCredentialTransport> getCredentialTransport(RoutingContext context) {
        return oidcAuthenticationMechanism.getCredentialTransport(context);
    }

    private Uni<SecurityIdentity> customAuthentication(RoutingContext context,
            IdentityProviderManager identityProviderManager) {
        if (authConfig.clientSecret.isEmpty()) {
            return oidcAuthenticationMechanism.authenticate(context, identityProviderManager);
        } else {
            final Pair<String, String> credentialsFromContext = CredentialsHelper
                    .extractCredentialsFromContext(context);
            if (credentialsFromContext != null) {
                String jwtToken = obtainAccessTokenPasswordGrant(
                        credentialsFromContext.getLeft(), credentialsFromContext.getRight());
                if (jwtToken != null) {
                    context.request().headers().set("Authorization", "Bearer " + jwtToken);
                    return oidcAuthenticationMechanism.authenticate(context,
                            identityProviderManager);
                }
            } else {
                return oidcAuthenticationMechanism.authenticate(context,
                        identityProviderManager);
            }
        }
        return Uni.createFrom().nullItem();
    }

    private String obtainAccessTokenPasswordGrant(String username, String password) {
        MultiMap form = MultiMap.caseInsensitiveMultiMap()
                .add("grant_type", "password")
                .add("client_id", authConfig.clientId)
                .add("client_secret", authConfig.clientSecret.orElseThrow())
                .add("username", username)
                .add("password", password);

        Buffer responseBody = webClient.postAbs(oidcTokenUrl)
                .sendForm(form)
                .toCompletionStage()
                .toCompletableFuture()
                .join()
                .bodyAsBuffer();

        if (responseBody == null) {
            return null;
        }
        JsonObject json = responseBody.toJsonObject();
        return json.getString("access_token");
    }

    private void setAuditLogger(RoutingContext context) {
        BiConsumer<RoutingContext, Throwable> failureHandler = context
                .get(QuarkusHttpUser.AUTH_FAILURE_HANDLER);
        BiConsumer<RoutingContext, Throwable> auditWrapper = (ctx, ex) -> {
            if (failureHandler != null) {
                failureHandler.accept(ctx, ex);
            }
            if (ctx.response().getStatusCode() >= 400) {
                Map<String, String> metadata = new HashMap<>();
                metadata.put("method", ctx.request().method().name());
                metadata.put("path", ctx.request().path());
                metadata.put("response_code", String.valueOf(ctx.response().getStatusCode()));
                if (ex != null) {
                    metadata.put("error_msg", ex.getMessage());
                }

                auditLog.log(authConfig.auditLogPrefix, "authenticate",
                        AuditHttpRequestContext.FAILURE, metadata,
                        new AuditHttpRequestInfo() {
                            @Override
                            public String getSourceIp() {
                                return ctx.request().remoteAddress().toString();
                            }

                            @Override
                            public String getForwardedFor() {
                                return ctx.request().getHeader(
                                        AuditHttpRequestContext.X_FORWARDED_FOR_HEADER);
                            }
                        });
            }
        };

        context.put(QuarkusHttpUser.AUTH_FAILURE_HANDLER, auditWrapper);
    }

    // Package-private for test access
    Uni<SecurityIdentity> authenticateWithClientCredentials(
            Pair<String, String> clientCredentials, RoutingContext context,
            IdentityProviderManager identityProviderManager) {
        String credentialsHash = getCredentialsHash(
                clientCredentials.getLeft() + clientCredentials.getRight());

        // Atomic read: single get() avoids the containsKey/get TOCTOU
        WrappedValue<RuntimeException> cachedFailure = cachedAuthFailures.get(credentialsHash);
        if (cachedFailure != null && !cachedFailure.isExpired()) {
            throw cachedFailure.getValue();
        }

        String jwtToken;
        try {
            jwtToken = fetchOrJoinToken(credentialsHash, clientCredentials);
        } catch (RuntimeException ex) {
            // A creator whose fetch failed with an auth rejection or server error already
            // recorded that exact exception before it let go of the future, and joiners
            // rethrow the same instance. The only exception nobody else records is the one a
            // joiner sees when the creator died on an Error, so write only when this
            // exception is not the cached one. That also keeps a burst of joiners from
            // sliding the TTL forward.
            if (isCacheable(ex)) {
                WrappedValue<RuntimeException> recorded = cachedAuthFailures.get(credentialsHash);
                if (recorded == null || recorded.getValue() != ex) {
                    cacheFailure(credentialsHash, ex);
                }
            }
            throw ex;
        }

        context.request().headers().set("Authorization", "Bearer " + jwtToken);
        return oidcAuthenticationMechanism.authenticate(context, identityProviderManager);
    }

    /**
     * Fetches a token or joins an in-flight fetch for the same credentials hash.
     *
     * <p>Uses a future-valued cache so the ConcurrentHashMap bin monitor is held only
     * long enough to register or look up a CompletableFuture. The actual blocking I/O
     * (with @Retry, up to ~4 s) runs outside the lock. Other threads with the same key
     * join() the future outside the lock; threads with different keys that happen to
     * hash to the same bin are not blocked.
     */
    private String fetchOrJoinToken(String credentialsHash,
            Pair<String, String> clientCredentials) {
        CompletableFuture<WrappedValue<String>> newFuture = new CompletableFuture<>();
        CompletableFuture<WrappedValue<String>> future = cachedAccessTokens.compute(
                credentialsHash, (key, existing) -> reuseOrReplace(key, existing, newFuture));

        // We are the creator: do the blocking fetch outside the lock
        if (future == newFuture) {
            try {
                WrappedValue<String> result = parent.getAccessToken(
                        clientCredentials, oidcTokenUrl);
                future.complete(result);
            } catch (RuntimeException ex) {
                // Keep this order: record the failure, then remove the future, then complete
                // it. reuseOrReplace lets a request through once the future is gone, so a
                // failure recorded after the remove leaves a window in which a second fetch
                // can succeed and then be hidden behind the late failure for the full TTL.
                // failureIsCachedBeforeTheFailedFutureIsReleased pins this order.
                if (isCacheable(ex)) {
                    cacheFailure(credentialsHash, ex);
                }
                // 2-arg remove: only removes if the value is still OUR future.
                // A concurrent compute() may have already replaced it.
                cachedAccessTokens.remove(credentialsHash, future);
                future.completeExceptionally(ex);
                throw ex;
            } finally {
                // The catch above covers RuntimeException only; on an Error the future
                // would stay in the map uncompleted. reuseOrReplace hands any not-done
                // future to every later caller, and join() has no timeout, so they would
                // block forever.
                //
                // A finally cannot see the throwable, so the real cause is not attached
                // here. It is not lost: the creator rethrows it and it propagates with a
                // full stack trace. Joining threads instead see this OidcAuthException, and
                // the one that reaches authenticateWithClientCredentials records it there.
                // With no joiner nothing is cached, and the next request starts a fresh
                // fetch.
                //
                // Note this covers a creator that dies on an Error, while @Timeout on
                // getAccessToken bounds a hung creator. Joiners also wait with a bounded
                // timeout below so a stalled creator can never park callers indefinitely.
                if (!future.isDone()) {
                    cachedAccessTokens.remove(credentialsHash, future);
                    future.completeExceptionally(new OidcAuthException(
                            "Token fetch thread died without completing the future"));
                }
            }
        }

        // Join outside the lock with a bounded timeout (no-op if we are the creator and it succeeded)
        try {
            return future.get(joinerTimeoutMillis(), TimeUnit.MILLISECONDS).getValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OidcAuthException("Interrupted while waiting for access token", e);
        } catch (TimeoutException e) {
            throw new OidcTokenWaitTimeoutException("Timed out waiting for access token", e);
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new OidcAuthException("Failed to obtain access token", cause);
        }
    }

    /**
     * Exception thrown when a joiner stops waiting for an in-flight token fetch. Unlike a fetch
     * failure observed by the creator, a joiner timeout must not be cached because the creator may
     * still succeed and populate the token cache.
     */
    static class OidcTokenWaitTimeoutException extends OidcAuthException {
        OidcTokenWaitTimeoutException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Failures worth holding for the configured failure-cache TTL: auth rejections and server
     * errors observed by the fetching thread. Joiner wait timeouts are excluded because they do not
     * indicate a failure of the OIDC fetch itself.
     */
    private static boolean isCacheable(RuntimeException ex) {
        if (ex instanceof OidcTokenWaitTimeoutException) {
            return false;
        }
        return ex instanceof UnauthorizedException
                || ex instanceof ForbiddenException
                || ex instanceof OidcAuthException
                || ex instanceof org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
    }

    private void cacheFailure(String credentialsHash, RuntimeException ex) {
        long ttlSeconds = authConfig != null
                ? authConfig.getFailureCacheTtlSeconds()
                : FAILURE_CACHE_TTL.toSeconds();
        cachedAuthFailures.put(credentialsHash,
                new WrappedValue<>(Duration.ofSeconds(ttlSeconds), Instant.now(), ex));
    }

    private long joinerTimeoutMillis() {
        long fetchBudgetMs = authConfig != null
                ? authConfig.getTokenFetchTimeoutMillis()
                : AuthConfig.DEFAULT_TOKEN_FETCH_TIMEOUT_SECONDS * 1_000L;
        return fetchBudgetMs + 1_000L;
    }

    private CompletableFuture<WrappedValue<String>> reuseOrReplace(
            String key,
            CompletableFuture<WrappedValue<String>> existing,
            CompletableFuture<WrappedValue<String>> newFuture) {
        if (existing != null) {
            if (!existing.isDone()) {
                return existing;
            }
            if (!existing.isCompletedExceptionally()) {
                WrappedValue<String> val = existing.join();
                if (!val.isExpired()) {
                    return existing;
                }
            }
        }
        WrappedValue<RuntimeException> failure = cachedAuthFailures.get(key);
        if (failure != null && !failure.isExpired()) {
            throw failure.getValue();
        }
        return newFuture;
    }

    private String getCredentialsHash(String credentials) {
        return DigestUtils.sha256Hex(credentials);
    }

    /**
     * Calculates how long to cache a given JWT. The token can be null (if authentication fails),
     * in which case the configured default expiration time will be used.
     */
    static Duration getAccessTokenExpiration(String jwtToken, AuthConfig authConfig,
            DefaultJWTParser jwtParser, Logger log) {
        if (jwtToken == null) {
            return Duration.ofMinutes(authConfig.accessTokenExpiration);
        }
        try {
            JsonWebToken parsedToken = jwtParser.parseOnly(jwtToken);

            Instant expirationInstant = Instant.ofEpochSecond(parsedToken.getExpirationTime())
                    .minusSeconds(authConfig.accessTokenExpirationOffset);
            Instant nowInstant = Instant.now();

            Duration timeUntilExpiration = Duration.between(nowInstant, expirationInstant);
            return timeUntilExpiration;
        } catch (ParseException e) {
            log.error("Error parsing JWT from auth server (client credentials grant).", e);
            return Duration.ofMinutes(authConfig.accessTokenExpiration);
        }
    }
}
