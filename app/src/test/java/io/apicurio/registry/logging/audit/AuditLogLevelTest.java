package io.apicurio.registry.logging.audit;

import com.fasterxml.jackson.databind.JsonNode;
import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.rest.v3.beans.UpdateConfigurationProperty;
import io.apicurio.registry.utils.tests.ApicurioTestTags;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;

import java.time.Duration;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The audit stream does not follow {@code apicurio.log.level}: an operator who quiets the registry's own
 * logs to WARN through the dynamic property still gets every audit event, while setting the audit category
 * itself above INFO does silence it.
 */
@QuarkusTest
@Tag(ApicurioTestTags.SLOW)
public class AuditLogLevelTest extends AbstractResourceTestBase {

    private static final String LOG_LEVEL = "apicurio.log.level";
    private static final String APICURIO_LOGGER = "io.apicurio";

    @AfterEach
    void restoreLogLevel() {
        given().pathParam("name", LOG_LEVEL).delete("/registry/v3/admin/config/properties/{name}").then()
                .statusCode(204);
        // Held past one tick of the scheduled job, so a tick that read WARN before the delete cannot
        // reapply it after this method returns.
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(30))
                .until(() -> Logger.getLogger(APICURIO_LOGGER).isLoggable(Level.INFO));
    }

    @Test
    void auditEventIsWrittenWhenApicurioLogLevelIsWarn() throws Exception {
        try (AuditLogCapture capture = new AuditLogCapture()) {
            capture.assertCapturing();

            UpdateConfigurationProperty update = new UpdateConfigurationProperty();
            update.setValue("WARN");
            given().contentType(ContentType.JSON).body(update).pathParam("name", LOG_LEVEL)
                    .put("/registry/v3/admin/config/properties/{name}").then().statusCode(204);
            // The scheduled job applies the stored value to the io.apicurio category.
            await().atMost(Duration.ofSeconds(30))
                    .until(() -> Level.WARNING.equals(Logger.getLogger(APICURIO_LOGGER).getLevel()));
            assertFalse(Logger.getLogger(APICURIO_LOGGER + ".registry.services").isLoggable(Level.INFO),
                    "apicurio.log.level=WARN quiets the registry's own INFO logs");

            String groupId = TestUtils.generateGroupId();
            Response response = given().contentType(ContentType.JSON)
                    .body("{\"groupId\": \"" + groupId + "\"}")
                    .post("/registry/v3/groups");
            assertEquals(200, response.statusCode());

            // The PUT above is audited too; eventFor picks this request's line by its Audit-ID.
            JsonNode event = capture.eventFor(response);
            assertEquals("post", event.get("verb").asText());
            assertEquals("createGroup", event.get("operation").asText());
            assertEquals("/apis/registry/v3/groups", event.get("requestURI").asText());
            assertEquals(groupId, event.at("/objectRef/groupId").asText());
            assertEquals("success", event.get("outcome").asText());
        }
    }

    @Test
    void raisingTheAuditCategoryAboveInfoSuppressesTheEvents() {
        Logger audit = Logger.getLogger(AuditLogSink.LOGGER_NAME);
        Level configured = audit.getLevel();
        try (AuditLogCapture capture = new AuditLogCapture()) {
            capture.assertCapturing();
            audit.setLevel(Level.WARNING);

            Response response = given().contentType(ContentType.JSON)
                    .body("{\"groupId\": \"" + TestUtils.generateGroupId() + "\"}")
                    .post("/registry/v3/groups");
            assertEquals(200, response.statusCode());
            assertNotNull(response.getHeader(AuditEventFilter.AUDIT_ID_HEADER), "the event is still produced");
            assertEquals(List.of(), capture.lines());
        } finally {
            audit.setLevel(configured);
        }
    }
}
