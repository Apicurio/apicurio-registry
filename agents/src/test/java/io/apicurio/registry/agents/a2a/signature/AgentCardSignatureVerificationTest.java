package io.apicurio.registry.agents.a2a.signature;

import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.storage.impl.sql.HandleFactory;
import io.apicurio.registry.storage.impl.sql.IDbUpgrader;
import io.apicurio.registry.storage.impl.sql.SqlStatements;
import io.apicurio.registry.storage.impl.sql.jdb.Handle;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.PublicJsonWebKey;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static io.apicurio.registry.agents.a2a.signature.SignatureVerificationProfiles.VERIFY_JWKS;
import static io.apicurio.registry.agents.a2a.signature.SignedCardRequests.artifactStatus;
import static io.apicurio.registry.agents.a2a.signature.SignedCardRequests.card;
import static io.apicurio.registry.agents.a2a.signature.SignedCardRequests.createCard;
import static io.apicurio.registry.agents.a2a.signature.SignedCardRequests.createVersion;
import static io.apicurio.registry.agents.a2a.signature.SignedCardRequests.discovery;
import static io.apicurio.registry.agents.a2a.signature.SignedCardRequests.publishDraft;
import static io.apicurio.registry.agents.a2a.signature.SignedCardRequests.setLabels;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Agent Card signature verification in {@code verify-if-present} mode, end to end: the write policy, the
 * verified signers of discovery results, the {@code signedBy} lookup, {@code jku} handling and key
 * rotation. Subclasses run the same tests on other storages.
 */
@QuarkusTest
@TestProfile(SignatureVerificationProfiles.VerifyIfPresent.class)
public class AgentCardSignatureVerificationTest extends AbstractResourceTestBase {

    /** The keys served at {@link SignatureVerificationProfiles#VERIFY_JWKS}, by kid. */
    private static final Map<String, PublicJsonWebKey> SERVED = new ConcurrentHashMap<>();
    private static PublicJsonWebKey trusted;

    @Inject
    HandleFactory handles;

    @Inject
    SqlStatements sqlStatements;

    @BeforeAll
    static void serveTrustedKey() {
        if (trusted == null) {
            trusted = TestCardSigner.generateKey("ES256", "trusted-" + UUID.randomUUID());
            SERVED.put(trusted.getKeyId(), trusted);
        }
        serveKeys();
    }

    private static void serveKeys() {
        JwksStub.get().serve(VERIFY_JWKS, TestCardSigner.jwks(SERVED.values().toArray(JsonWebKey[]::new)));
    }

    private static String skill() {
        return "skill-" + UUID.randomUUID();
    }

    private static Response search(String skill, String signedBy) {
        var request = discovery().queryParam("skill", skill);
        if (signedBy != null) {
            request = request.queryParam("signedBy", signedBy);
        }
        Response response = request.get("/.well-known/agents");
        response.then().statusCode(200);
        return response;
    }

    /** The signer identity of a key in the configured key set: {@code <key set URL>#<kid>}. */
    private static String signer(JsonWebKey key) {
        return JwksStub.url(VERIFY_JWKS) + "#" + key.getKeyId();
    }

    @Test
    void unsignedCardIsAcceptedAndHasNoVerifiedSigner() {
        String group = TestUtils.generateGroupId();
        String skill = skill();

        createCard(group, "unsigned", card(skill), false).then().statusCode(200);

        search(skill, null).then().body("count", equalTo(1)).body("agents[0].verifiedSigners", empty());
    }

    @Test
    void validSignatureIsAcceptedAndReportedAsVerified() {
        String group = TestUtils.generateGroupId();
        String skill = skill();

        createCard(group, "signed", TestCardSigner.sign(card(skill), trusted, "ES256"), false).then().statusCode(200);

        search(skill, null).then().body("count", equalTo(1))
                .body("agents[0].verifiedSigners", contains(signer(trusted)));
        search(skill, signer(trusted)).then().body("count", equalTo(1))
                .body("agents[0].artifactId", equalTo("signed"));
    }

    @Test
    void cardWithOnlyAnInvalidSignatureIsRejectedEvenOnADryRun() {
        String group = TestUtils.generateGroupId();
        String signed = TestCardSigner.sign(card(skill()), trusted, "ES256");
        String tampered = signed.replace("Weather Agent", "Evil Agent");
        String signatureValue = signed.substring(signed.indexOf("\"signature\":\"") + 13).split("\"")[0];

        for (boolean dryRun : new boolean[] { true, false }) {
            Response response = createCard(group, "tampered", tampered, dryRun);

            response.then().statusCode(400)
                    .body("causes.description", contains(
                            "Signature by kid '" + trusted.getKeyId() + "' rejected: invalid signature"))
                    .body("causes.context", contains("/signatures/0"));
            String body = response.asString();
            assertFalse(body.contains(signatureValue), "the signature value must not be echoed");
            assertFalse(body.contains(trusted.toJson(JsonWebKey.OutputControlLevel.PUBLIC_ONLY)),
                    "key material must not be echoed");
            assertFalse(body.contains("\"keys\""), "the key set must not be echoed");
        }
        artifactStatus(group, "tampered").then().statusCode(404);
    }

    /**
     * A card that only a lenient parser reads (a duplicate {@code signatures} member, or content after the
     * root value) cannot be shown to be unsigned, so it is not accepted as an unsigned card.
     */
    @Test
    void ambiguousCardIsNotAcceptedAsUnsigned() {
        String group = TestUtils.generateGroupId();
        String signed = TestCardSigner.sign(card(skill()), trusted, "ES256");
        String signaturesThenEmpty = signed.substring(0, signed.length() - 1) + ",\"signatures\":[]}";
        String signaturesThenNull = signed.substring(0, signed.length() - 1) + ",\"signatures\":null}";
        String trailing = card(skill()) + " " + signed;

        for (String ambiguous : List.of(signaturesThenEmpty, signaturesThenNull, trailing)) {
            createCard(group, "ambiguous", ambiguous, false).then().statusCode(400)
                    .body("causes.description", contains(
                            "The Agent Card cannot be canonicalized (RFC 8785): no verifiable signature"));
        }
        artifactStatus(group, "ambiguous").then().statusCode(404);
    }

    @Test
    void newVersionWithAnUnknownKeyIsRejected() {
        String group = TestUtils.generateGroupId();
        String skill = skill();
        PublicJsonWebKey stranger = TestCardSigner.generateKey("EdDSA", "stranger-" + UUID.randomUUID());
        createCard(group, "versioned", card(skill), false).then().statusCode(200);

        createVersion(group, "versioned", TestCardSigner.sign(card(skill).replace("1.0.0", "1.0.1"), stranger,
                "EdDSA")).then().statusCode(400)
                .body("causes.description", contains(
                        "Signature by kid '" + stranger.getKeyId() + "' rejected: unknown key"));
    }

    @Test
    void draftIsCheckedWhenItIsPublished() {
        String group = TestUtils.generateGroupId();
        String tampered = TestCardSigner.sign(card(skill()), trusted, "ES256").replace("Forecasts", "Lies");

        createCard(group, "draft", tampered, false, true).then().statusCode(200);

        publishDraft(group, "draft", "1").then().statusCode(400)
                .body("causes.description", contains(
                        "Signature by kid '" + trusted.getKeyId() + "' rejected: invalid signature"));
    }

    /** One trusted signature and one by an unknown key: accepted, and found only by the trusted kid. */
    @Test
    void cardSignedByATrustedAndAnUnknownKey() {
        String group = TestUtils.generateGroupId();
        String skill = skill();
        PublicJsonWebKey unknown = TestCardSigner.generateKey("ES256", "unknown-" + UUID.randomUUID());
        String twiceSigned = TestCardSigner.sign(TestCardSigner.sign(card(skill), unknown, "ES256"), trusted, "ES256");

        createCard(group, "twice-signed", twiceSigned, false).then().statusCode(200);

        search(skill, null).then().body("agents[0].verifiedSigners", contains(signer(trusted)));
        search(skill, signer(trusted)).then().body("count", equalTo(1))
                .body("agents[0].artifactId", equalTo("twice-signed"));
        search(skill, signer(unknown)).then().body("count", equalTo(0));
    }

    @Test
    void jkuOnAHostOutsideTheAllowListIsNeverFetched() {
        String group = TestUtils.generateGroupId();
        String path = "/verify/jku-denied-" + UUID.randomUUID();
        PublicJsonWebKey key = TestCardSigner.generateKey("ES256", "jku-denied-" + UUID.randomUUID());
        JwksStub.get().serve(path, TestCardSigner.jwks(key));
        // The same stub, named "localhost", which is not in the allow-list.
        String signed = TestCardSigner.sign(card(skill()), key, "ES256", Map.of("alg", "ES256", "typ", "JOSE",
                "kid", key.getKeyId(), "jku", JwksStub.url("localhost", path)));

        createCard(group, "jku-denied", signed, false).then().statusCode(400)
                .body("causes.description", contains("Signature by kid '" + key.getKeyId() + "' rejected: unknown key"));

        assertEquals(0, JwksStub.get().requestCount(path));
    }

    @Test
    void jkuOnAnAllowListedHostIsFetched() {
        String group = TestUtils.generateGroupId();
        String skill = skill();
        String path = "/verify/jku-allowed-" + UUID.randomUUID();
        PublicJsonWebKey key = TestCardSigner.generateKey("RS256", "jku-allowed-" + UUID.randomUUID());
        JwksStub.get().serve(path, TestCardSigner.jwks(key));
        String signed = TestCardSigner.sign(card(skill), key, "RS256", Map.of("alg", "RS256", "typ", "JOSE",
                "kid", key.getKeyId(), "jku", JwksStub.url("127.0.0.1", path)));

        createCard(group, "jku-allowed", signed, false).then().statusCode(200);

        assertEquals(1, JwksStub.get().requestCount(path));
        String signer = JwksStub.url("127.0.0.1", path) + "#" + key.getKeyId();
        search(skill, signer).then().body("count", equalTo(1))
                .body("agents[0].verifiedSigners", contains(signer));
    }

    @Test
    void rotatedKeyVerifiesOnceItIsPublished() {
        String group = TestUtils.generateGroupId();
        String skill = skill();
        PublicJsonWebKey rotated = TestCardSigner.generateKey("PS256", "rotated-" + UUID.randomUUID());
        String signed = TestCardSigner.sign(card(skill), rotated, "PS256");
        createCard(group, "rotated", signed, true).then().statusCode(400);

        SERVED.put(rotated.getKeyId(), rotated);
        serveKeys();

        // An unknown kid refreshes the key set at most once per cache-ttl, so this may take a retry.
        // Dry runs only, so a retry writes nothing.
        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> createCard(group, "rotated", signed, true).then().statusCode(200));
        createCard(group, "rotated", signed, false).then().statusCode(200);
        search(skill, signer(rotated)).then().body("count", equalTo(1))
                .body("agents[0].verifiedSigners", contains(signer(rotated)));
    }

    @Test
    void removedKeyStopsBeingReportedWithoutAnyWrite() {
        String group = TestUtils.generateGroupId();
        String skill = skill();
        PublicJsonWebKey removable = TestCardSigner.generateKey("EdDSA", "removable-" + UUID.randomUUID());
        SERVED.put(removable.getKeyId(), removable);
        serveKeys();
        String signed = TestCardSigner.sign(card(skill), removable, "EdDSA");
        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> createCard(group, "removable", signed, true).then().statusCode(200));
        createCard(group, "removable", signed, false).then().statusCode(200);
        search(skill, signer(removable)).then().body("count", equalTo(1))
                .body("agents[0].verifiedSigners", contains(signer(removable)));

        SERVED.remove(removable.getKeyId());
        serveKeys();

        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            search(skill, null).then().body("count", equalTo(1)).body("agents[0].verifiedSigners", empty());
            search(skill, signer(removable)).then().body("count", equalTo(0));
        });
    }

    @Test
    void labelsCannotCreateOrRemoveAVerifiedSigner() {
        String group = TestUtils.generateGroupId();
        String unsignedSkill = skill();
        String signedSkill = skill();
        createCard(group, "unsigned", card(unsignedSkill), false).then().statusCode(200);
        createCard(group, "signed", TestCardSigner.sign(card(signedSkill), trusted, "ES256"), false).then()
                .statusCode(200);

        Map<String, String> forged = Map.of("signedBy", trusted.getKeyId(), "verifiedSigners", trusted.getKeyId(),
                "apicurio.a2a.signer", trusted.getKeyId());
        setLabels(group, "unsigned", forged);
        setLabels(group, "signed", Map.of("verifiedSigners", "", "signedBy", "nobody"));

        search(unsignedSkill, null).then().body("agents[0].verifiedSigners", empty());
        search(unsignedSkill, signer(trusted)).then().body("count", equalTo(0));
        search(signedSkill, null).then().body("agents[0].verifiedSigners", contains(signer(trusted)));
        search(signedSkill, signer(trusted)).then().body("count", equalTo(1));
    }

    /**
     * A signer is a key set and a kid: another key set publishing the same kid is another signer, and a
     * bare kid, which could mean either, is refused.
     */
    @Test
    void signersWithTheSameKidInDifferentKeySetsAreDistinct() {
        String group = TestUtils.generateGroupId();
        String skill = skill();
        String path = "/verify/jku-same-kid-" + UUID.randomUUID();
        PublicJsonWebKey sameKid = TestCardSigner.generateKey("ES256", trusted.getKeyId());
        JwksStub.get().serve(path, TestCardSigner.jwks(sameKid));
        String jkuSigner = JwksStub.url("127.0.0.1", path) + "#" + trusted.getKeyId();
        String signed = TestCardSigner.sign(card(skill), sameKid, "ES256", Map.of("alg", "ES256", "typ", "JOSE",
                "kid", trusted.getKeyId(), "jku", JwksStub.url("127.0.0.1", path)));

        createCard(group, "same-kid", signed, false).then().statusCode(200);

        search(skill, null).then().body("agents[0].verifiedSigners", contains(jkuSigner));
        search(skill, jkuSigner).then().body("count", equalTo(1));
        search(skill, signer(trusted)).then().body("count", equalTo(0));
        discovery().queryParam("signedBy", trusted.getKeyId()).get("/.well-known/agents").then().statusCode(400)
                .body("detail", containsString("<key set URL>#<kid>"));
    }

    @Test
    void signedByMustNotBeBlank() {
        discovery().queryParam("signedBy", " ").get("/.well-known/agents").then().statusCode(400)
                .body("detail", containsString("signedBy"));
    }

    @Test
    void verifiedSignersAreAlsoInTheV3WellKnownSearch() {
        String group = TestUtils.generateGroupId();
        String skill = skill();
        createCard(group, "signed", TestCardSigner.sign(card(skill), trusted, "ES256"), false).then().statusCode(200);

        RestAssured.given().queryParam("skill", skill).queryParam("signedBy", signer(trusted))
                .get("/registry/v3/well-known/agents").then().statusCode(200).body("count", equalTo(1))
                .body("agents[0].verifiedSigners", contains(signer(trusted)));
    }

    @Test
    void keySetTrickledPastTheDeadlineFailsClosedWithoutHanging() {
        String group = TestUtils.generateGroupId();
        String path = "/verify/jku-slow-" + UUID.randomUUID();
        PublicJsonWebKey key = TestCardSigner.generateKey("ES256", "jku-slow-" + UUID.randomUUID());
        // Headers at once, then one byte every 100 ms: far longer than the profile's 2-second budget.
        JwksStub.get().serveSlowly(path, TestCardSigner.jwks(key), 100);
        String signed = TestCardSigner.sign(card(skill()), key, "ES256", Map.of("alg", "ES256", "typ", "JOSE",
                "kid", key.getKeyId(), "jku", JwksStub.url("127.0.0.1", path)));
        long start = System.nanoTime();

        createCard(group, "jku-slow", signed, false).then().statusCode(400)
                .body("causes.description", contains("Signature by kid '" + key.getKeyId() + "' rejected: unknown key"));

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - start).toMillis();
        assertTrue(elapsedMillis < 10_000, "the write took " + elapsedMillis + " ms");
        assertTrue(JwksStub.get().requestCount(path) >= 1);
    }

    /**
     * A signed card indexed by the extraction from before claimed kids were indexed (no {@code signer}
     * rows) is not a {@code signedBy} candidate until the real 115 to 116 upgrade re-indexes Agent Cards.
     * SQL storage only: KafkaSQL rebuilds its index from the journal when it starts.
     */
    @Test
    void upgradeReindexesSignedCardsStoredBeforeSignersWereIndexed() {
        Assumptions.assumeFalse("kafkasql".equals(
                ConfigProvider.getConfig().getOptionalValue("apicurio.storage.kind", String.class).orElse("sql")));
        String group = TestUtils.generateGroupId();
        String skill = skill();
        createCard(group, "pre-upgrade", TestCardSigner.sign(card(skill), trusted, "ES256"), false).then()
                .statusCode(200);
        handles.withHandleNoException((Handle handle) -> {
            handle.createUpdate("DELETE FROM artifact_structured_content WHERE groupId = ? AND elementType IN (?, ?)")
                    .bind(0, group).bind(1, "agent_card:signer").bind(2, "agent_card:signer-jku").execute();
            handle.createUpdate("UPDATE apicurio SET propValue = '115' WHERE propName = 'db_version'").execute();
            return null;
        });
        search(skill, signer(trusted)).then().body("count", equalTo(0));
        search(skill, null).then().body("agents[0].verifiedSigners", contains(signer(trusted)));

        List<String> statements = sqlStatements.databaseUpgrade(115, 116);
        handles.withHandleNoException((Handle handle) -> {
            for (String statement : statements) {
                if (statement.startsWith("UPGRADER:")) {
                    String className = statement.substring("UPGRADER:".length()).trim();
                    ((IDbUpgrader) Class.forName(className).getConstructor().newInstance()).upgrade(handle);
                } else {
                    handle.createUpdate(statement).execute();
                }
            }
            return null;
        });

        assertEquals("116", handles.withHandleNoException((Handle handle) -> handle
                .createQuery("SELECT propValue FROM apicurio WHERE propName = 'db_version'")
                .map(rs -> rs.getString("propValue")).one()));
        search(skill, signer(trusted)).then().body("count", equalTo(1))
                .body("agents[0].artifactId", equalTo("pre-upgrade"));
    }
}
