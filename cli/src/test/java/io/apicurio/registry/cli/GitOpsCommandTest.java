package io.apicurio.registry.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.apicurio.registry.cli.config.Config;
import io.apicurio.registry.cli.services.Client;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static io.apicurio.registry.cli.utils.Mapper.MAPPER;
import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
public class GitOpsCommandTest {

    private static final String STATUS_PATH = "/apis/registry/v3/admin/gitops/status";
    private static final String SYNC_PATH = "/apis/registry/v3/admin/gitops/sync";
    private static final String VALIDATE_PATH = "/apis/registry/v3/admin/gitops/validate";

    private static final String CONFIG_JSON = """
            {
              "installation-version": 1,
              "config": {
                "update.check-enabled": "false"
              },
              "context": {}
            }""";

    private static final String STATUS_BASELINE_BODY = """
            {
              "syncState": "IDLE",
              "lastSuccessfulSync": "2026-08-31T09:50:00Z",
              "lastSyncAttempt": "2026-08-31T10:00:00Z",
              "groupCount": 5,
              "artifactCount": 12,
              "versionCount": 28,
              "errors": [],
              "sources": {
                "main-repo": "abc1234"
              }
            }""";

    private static final String STATUS_BODY = """
            {
              "syncState": "IDLE",
              "lastSuccessfulSync": "2026-08-31T10:15:30Z",
              "lastSyncAttempt": "2026-08-31T10:15:30Z",
              "groupCount": 5,
              "artifactCount": 12,
              "versionCount": 28,
              "errors": [],
              "sources": {
                "main-repo": "abc1234",
                "staging-repo": "def5678"
              }
            }""";

    private static final String STATUS_WITH_WARNING = """
            {
              "syncState": "IDLE",
              "lastSuccessfulSync": "2026-08-31T10:15:30Z",
              "lastSyncAttempt": "2026-08-31T10:15:30Z",
              "groupCount": 1,
              "artifactCount": 2,
              "versionCount": 2,
              "errors": [],
              "warnings": [
                {
                  "detail": "3 metadata files use GitOps data format version v0.",
                  "source": "main-repo",
                  "count": 3,
                  "examplePath": "groups/my-group/artifacts/my-artifact.registry.yaml"
                }
              ],
              "sources": {
                "main-repo": "abc1234"
              }
            }""";

    private static final String STATUS_LOADING_BODY = """
            {
              "syncState": "LOADING",
              "groupCount": 0,
              "artifactCount": 0,
              "versionCount": 0,
              "errors": [],
              "sources": {}
            }""";

    private static final String STATUS_ERROR_BODY = """
            {
              "syncState": "ERROR",
              "lastSyncAttempt": "2026-08-31T10:15:30Z",
              "groupCount": 0,
              "artifactCount": 0,
              "versionCount": 0,
              "errors": [
                {
                  "detail": "Failed to clone repository",
                  "source": "default"
                }
              ],
              "sources": {}
            }""";

    private static final String VALIDATE_TASK_PENDING = """
            {
              "taskId": "task-001",
              "type": "pull",
              "repoId": "my-repo",
              "ref": "main",
              "state": "pending"
            }""";

    private static final String VALIDATE_TASK_SUCCESS = """
            {
              "taskId": "task-001",
              "type": "pull",
              "repoId": "my-repo",
              "ref": "main",
              "state": "completed",
              "result": "success",
              "groupCount": 3,
              "artifactCount": 7,
              "versionCount": 15,
              "errors": []
            }""";

    private static final String VALIDATE_TASK_WITH_WARNING = """
            {
              "taskId": "task-001",
              "type": "pull",
              "repoId": "my-repo",
              "ref": "main",
              "state": "completed",
              "result": "success",
              "groupCount": 1,
              "artifactCount": 2,
              "versionCount": 2,
              "errors": [],
              "warnings": [
                {
                  "detail": "1 metadata file uses GitOps data format version v0.",
                  "source": "my-repo",
                  "count": 1,
                  "examplePath": "artifact-person.registry.yaml"
                }
              ]
            }""";

    private static final String VALIDATE_TASK_FAILURE = """
            {
              "taskId": "task-002",
              "type": "pull",
              "repoId": "my-repo",
              "ref": "feature/broken",
              "state": "completed",
              "result": "failure",
              "groupCount": 0,
              "artifactCount": 0,
              "versionCount": 0,
              "errors": [
                {
                  "detail": "Schema contains breaking change",
                  "source": "my-repo",
                  "context": "schemas/user.avsc"
                }
              ]
            }""";

    private static final String ROUTE_COOKIE = "route=replica-1";

    private static WireMockServer wireMock;

    @TempDir
    Path acrHome;

    @Inject
    Config config;

    @Inject
    Client client;

    @Inject
    CommandLine.IFactory factory;

    private CommandLine cmd;
    private StringWriter out;
    private StringWriter err;

    @BeforeAll
    public static void startWireMock() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
    }

    @AfterAll
    public static void stopWireMock() {
        if (wireMock != null) {
            wireMock.stop();
        }
    }

    @BeforeEach
    public void setUp() throws Exception {
        wireMock.resetAll();

        Files.writeString(acrHome.resolve("config.json"), CONFIG_JSON);
        config.reset();
        config.setAcrCurrentHomePath(acrHome);
        client.reset();

        cmd = new CommandLine(new Acr(), factory);
        out = new StringWriter();
        err = new StringWriter();
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        config.setStdOut(value -> out.write(value));
        config.setStdErr(value -> err.write(value));

        assertThat(cmd.execute("context", "create", "test", "http://localhost:" + wireMock.port())).isZero();
    }

    @AfterEach
    public void tearDown() {
        config.reset();
        client.reset();
    }

    @Test
    void gitOpsHelpExitsSuccessfully() {
        assertThat(cmd.execute("gitops", "--help")).isZero();
        assertThat(out.toString()).contains("gitops");
    }

    @Test
    void gitOpsStatusHelpExitsSuccessfully() {
        assertThat(cmd.execute("gitops", "status", "--help")).isZero();
        assertThat(out.toString()).contains("status");
    }

    @Test
    void gitOpsSyncHelpExitsSuccessfully() {
        assertThat(cmd.execute("gitops", "sync", "--help")).isZero();
        assertThat(out.toString()).contains("sync");
    }

    @Test
    void gitOpsValidateHelpExitsSuccessfully() {
        assertThat(cmd.execute("gitops", "validate", "--help")).isZero();
        assertThat(out.toString()).contains("validate");
    }

    @Test
    void statusDisplaysTableOutput() {
        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_BODY)));

        assertThat(cmd.execute("gitops", "status")).isZero();

        final var output = out.toString();
        assertThat(output)
                .contains("Sync State")
                .contains("IDLE")
                .contains("Groups")
                .contains("5")
                .contains("Artifacts")
                .contains("12");
    }

    @Test
    void statusDisplaysJsonOutput() {
        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_BODY)));

        assertThat(cmd.execute("gitops", "status", "-o", "json")).isZero();

        final var output = out.toString();
        assertThat(output)
                .contains("\"syncState\"")
                .contains("IDLE");
    }

    @Test
    void statusShowsWarningsInTable() {
        stubStatus(STATUS_WITH_WARNING);

        assertThat(cmd.execute("gitops", "status")).isZero();

        assertThat(out.toString())
                .contains("Warnings")
                .contains("[main-repo] 3 metadata files use GitOps data format version v0.");
    }

    @Test
    void statusShowsWarningsInJson() throws Exception {
        stubStatus(STATUS_WITH_WARNING);

        final var json = executeForJson("gitops", "status", "-o", "json");

        assertThat(json.get("warnings")).isEqualTo(MAPPER.readTree("""
                [{
                  "detail": "3 metadata files use GitOps data format version v0.",
                  "source": "main-repo",
                  "count": 3,
                  "examplePath": "groups/my-group/artifacts/my-artifact.registry.yaml"
                }]"""));
    }

    @Test
    void syncFireAndForget() {
        wireMock.stubFor(post(urlEqualTo(SYNC_PATH))
                .willReturn(aResponse().withStatus(204)));

        assertThat(cmd.execute("gitops", "sync")).isZero();

        final var output = out.toString();
        assertThat(output).contains("Synchronization requested.");
        wireMock.verify(1, postRequestedFor(urlEqualTo(SYNC_PATH)));
    }

    @Test
    void syncWaitSucceedsWhenIdle() {
        stubSyncWaitBaseline("sync-wait");

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario("sync-wait")
                .whenScenarioStateIs("baseline-fetched")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_LOADING_BODY))
                .willSetStateTo("loading"));

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario("sync-wait")
                .whenScenarioStateIs("loading")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_BODY)));

        assertThat(cmd.execute("gitops", "sync", "--wait", "--timeout", "10")).isZero();

        final var output = out.toString();
        assertThat(output)
                .contains("Sync State")
                .contains("IDLE");
    }

    @Test
    void syncWaitSucceedsOnImmediateIdle() {
        stubSyncWaitBaseline("sync-immediate-idle");

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario("sync-immediate-idle")
                .whenScenarioStateIs("baseline-fetched")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_BODY)));

        assertThat(cmd.execute("gitops", "sync", "--wait", "--timeout", "10")).isZero();

        final var output = out.toString();
        assertThat(output)
                .contains("Sync State")
                .contains("IDLE");
    }

    @Test
    void syncWaitSkipsStaleIdleBeforeTimestampAdvances() {
        stubSyncWaitBaseline("sync-stale-idle");

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario("sync-stale-idle")
                .whenScenarioStateIs("baseline-fetched")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_BASELINE_BODY))
                .willSetStateTo("stale-observed"));

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario("sync-stale-idle")
                .whenScenarioStateIs("stale-observed")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_BODY)));

        assertThat(cmd.execute("gitops", "sync", "--wait", "--timeout", "10")).isZero();

        final var output = out.toString();
        assertThat(output)
                .contains("Sync State")
                .contains("IDLE")
                .contains("10:15:30");
    }

    @Test
    void syncWaitFailsOnError() {
        stubSyncWaitBaseline("sync-error");

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario("sync-error")
                .whenScenarioStateIs("baseline-fetched")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_ERROR_BODY)));

        final int exitCode = cmd.execute("gitops", "sync", "--wait", "--timeout", "10");
        assertThat(exitCode).isEqualTo(1);

        final var output = out.toString();
        assertThat(output).contains("ERROR");

        final var error = err.toString();
        assertThat(error).contains("Synchronization failed.");
    }

    @Test
    void syncWaitTimesOut() {
        stubSyncWaitBaseline("sync-timeout");

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario("sync-timeout")
                .whenScenarioStateIs("baseline-fetched")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_LOADING_BODY)));

        final int exitCode = cmd.execute("gitops", "sync", "--wait", "--timeout", "3");
        assertThat(exitCode).isEqualTo(1);

        final var error = err.toString();
        assertThat(error).contains("timed out");
    }

    private void stubSyncWaitBaseline(final String scenario) {
        wireMock.stubFor(post(urlEqualTo(SYNC_PATH))
                .willReturn(aResponse().withStatus(204)));

        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .inScenario(scenario)
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(STATUS_BASELINE_BODY))
                .willSetStateTo("baseline-fetched"));
    }

    @Test
    void validateTimesOut() {
        wireMock.stubFor(post(urlEqualTo(VALIDATE_PATH))
                .willReturn(aResponse()
                        .withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_PENDING)));

        wireMock.stubFor(get(urlMatching(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_PENDING)));

        final int exitCode = cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main", "--timeout", "3");
        assertThat(exitCode).isEqualTo(1);

        final var error = err.toString();
        assertThat(error).contains("timed out");
    }

    @Test
    void validateSuccessReturnsZero() {
        wireMock.stubFor(post(urlEqualTo(VALIDATE_PATH))
                .willReturn(aResponse()
                        .withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_PENDING)));

        wireMock.stubFor(get(urlMatching(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_SUCCESS)));

        wireMock.stubFor(delete(urlMatching(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse().withStatus(204)));

        assertThat(cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main")).isZero();

        final var output = out.toString();
        assertThat(output).contains("success");
    }

    @Test
    void validateFailureReturnsOne() {
        wireMock.stubFor(post(urlEqualTo(VALIDATE_PATH))
                .willReturn(aResponse()
                        .withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_FAILURE.replace("task-002", "task-003"))));

        wireMock.stubFor(get(urlMatching(VALIDATE_PATH + "/task-003"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_FAILURE.replace("task-002", "task-003"))));

        wireMock.stubFor(delete(urlMatching(VALIDATE_PATH + "/task-003"))
                .willReturn(aResponse().withStatus(204)));

        final int exitCode = cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "feature/broken");
        assertThat(exitCode).isEqualTo(1);

        final var output = out.toString();
        assertThat(output)
                .contains("failure")
                .contains("Schema contains breaking change");
    }

    @Test
    void validateShowsWarningsInTable() {
        stubValidateTask(VALIDATE_TASK_WITH_WARNING);

        // A warning does not fail the validation
        assertThat(cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main")).isZero();

        assertThat(out.toString())
                .contains("success")
                .contains("Warnings")
                .contains("[my-repo] 1 metadata file uses GitOps data format version v0.");
    }

    @Test
    void validateShowsWarningsInJson() throws Exception {
        stubValidateTask(VALIDATE_TASK_WITH_WARNING);

        final var json = executeForJson("gitops", "validate", "--repo", "my-repo", "--ref", "main", "-o", "json");

        // The warning's fields are checked in statusShowsWarningsInJson; this only checks validate includes it
        final var warnings = json.path("warnings");
        assertThat(warnings.size()).isEqualTo(1);
        assertThat(warnings.get(0).get("source").asText()).isEqualTo("my-repo");
    }

    private void stubStatus(final String body) {
        wireMock.stubFor(get(urlEqualTo(STATUS_PATH))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body)));
    }

    /**
     * Stubs a validation that is accepted as task-001 and then completes with the given task body.
     */
    private void stubValidateTask(final String completedTask) {
        wireMock.stubFor(post(urlEqualTo(VALIDATE_PATH))
                .willReturn(aResponse()
                        .withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_PENDING)));

        wireMock.stubFor(get(urlMatching(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(completedTask)));

        wireMock.stubFor(delete(urlMatching(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse().withStatus(204)));
    }

    /**
     * Runs a command and parses its JSON output, ignoring what setUp printed.
     */
    private JsonNode executeForJson(final String... args) throws Exception {
        out.getBuffer().setLength(0);
        assertThat(cmd.execute(args))
                .as("exit code; stderr: %s; stdout: %s", err, out)
                .isZero();
        return MAPPER.readTree(out.toString());
    }

    @Test
    void validateNoWaitReturnsImmediately() {
        wireMock.stubFor(post(urlEqualTo(VALIDATE_PATH))
                .willReturn(aResponse()
                        .withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_PENDING)));

        assertThat(cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main", "--no-wait")).isZero();

        final var output = out.toString();
        assertThat(output).contains("task-001");
    }

    @Test
    void validateMissingRequiredArgsFailsWithUsageError() {
        final int exitCode = cmd.execute("gitops", "validate");
        assertThat(exitCode).isEqualTo(2);
    }

    @Test
    void validateJsonOutput() {
        wireMock.stubFor(post(urlEqualTo(VALIDATE_PATH))
                .willReturn(aResponse()
                        .withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_PENDING)));

        wireMock.stubFor(get(urlMatching(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_SUCCESS)));

        wireMock.stubFor(delete(urlMatching(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse().withStatus(204)));

        assertThat(cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main", "-o", "json")).isZero();

        final var output = out.toString();
        assertThat(output)
                .contains("\"taskId\"")
                .contains("\"result\"")
                .contains("success");
    }

    @Test
    void validateSendsBackCookieSetOnPost() {
        stubValidateSettingRouteCookie();

        assertThat(cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main")).isZero();

        assertRouteCookieSentAfterPost();
    }

    @Test
    void validateWithBasicAuthSendsBackCookieSetOnPost() {
        assertThat(cmd.execute("login", "--username", "alice", "--password", "secret")).isZero();
        stubValidateSettingRouteCookie();

        assertThat(cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main")).isZero();

        assertRouteCookieSentAfterPost();
        wireMock.verify(1, getRequestedFor(urlEqualTo(VALIDATE_PATH + "/task-001"))
                .withHeader("Authorization", equalTo("Basic YWxpY2U6c2VjcmV0")));
    }

    @Test
    void validateWithOAuth2SendsBackCookieSetOnPost() {
        assertThat(cmd.execute("login", "--token-endpoint", "http://localhost:" + wireMock.port() + "/token",
                "--client-id", "acr", "--client-secret", "secret")).isZero();
        wireMock.stubFor(post(urlEqualTo("/token"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"access_token":"token-123","token_type":"Bearer","expires_in":300}""")));
        stubValidateSettingRouteCookie();

        assertThat(cmd.execute("gitops", "validate", "--repo", "my-repo", "--ref", "main")).isZero();

        assertRouteCookieSentAfterPost();
        wireMock.verify(1, getRequestedFor(urlEqualTo(VALIDATE_PATH + "/task-001"))
                .withHeader("Authorization", equalTo("Bearer token-123")));
    }

    private void stubValidateSettingRouteCookie() {
        wireMock.stubFor(post(urlEqualTo(VALIDATE_PATH))
                .willReturn(aResponse()
                        .withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withHeader("Set-Cookie", ROUTE_COOKIE + "; Path=/; HttpOnly")
                        .withBody(VALIDATE_TASK_PENDING)));

        wireMock.stubFor(get(urlEqualTo(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(VALIDATE_TASK_SUCCESS)));

        wireMock.stubFor(delete(urlEqualTo(VALIDATE_PATH + "/task-001"))
                .willReturn(aResponse().withStatus(204)));
    }

    private void assertRouteCookieSentAfterPost() {
        wireMock.verify(1, postRequestedFor(urlEqualTo(VALIDATE_PATH)).withoutHeader("Cookie"));
        wireMock.verify(1, getRequestedFor(urlEqualTo(VALIDATE_PATH + "/task-001"))
                .withHeader("Cookie", equalTo(ROUTE_COOKIE)));
        wireMock.verify(1, deleteRequestedFor(urlEqualTo(VALIDATE_PATH + "/task-001"))
                .withHeader("Cookie", equalTo(ROUTE_COOKIE)));
    }
}
