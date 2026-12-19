package io.apicurio.registry.noprofile.ccompat.rest.v7;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.apicurio.registry.AbstractResourceTestBase;
import io.apicurio.registry.ccompat.rest.ContentTypes;
import io.apicurio.registry.ccompat.rest.v7.beans.ConfigUpdateRequest;
import io.apicurio.registry.ccompat.rest.v7.beans.RegisterSchemaRequest;
import io.apicurio.registry.ccompat.rest.v7.beans.SchemaId;
import io.apicurio.registry.rules.compatibility.CompatibilityLevel;
import io.apicurio.registry.utils.tests.TestUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.equalTo;

@QuarkusTest
public class ConfluentCompatibilityConfigTest extends AbstractResourceTestBase {

    @Test
    public void testGlobalConfig() {
        ConfigUpdateRequest backward = new ConfigUpdateRequest();
        backward.setCompatibility(CompatibilityLevel.BACKWARD.name());
        given().when().contentType(ContentTypes.JSON).body(backward).put("/ccompat/v7/config").then()
                .statusCode(200).body("compatibility", equalTo(CompatibilityLevel.BACKWARD.toString()));

        given().when().get("/ccompat/v7/config").then().statusCode(200).body("compatibilityLevel",
                equalTo(CompatibilityLevel.BACKWARD.toString()));
    }

    @Test
    public void testSubjectConfig() throws Exception {
        ConfigUpdateRequest backward = new ConfigUpdateRequest();
        backward.setCompatibility(CompatibilityLevel.BACKWARD.name());

        var subject = TestUtils.generateSubject();
        var schema = "{\"type\" : \"string\"}";

        var objectMapper = new ObjectMapper();

        var schemaContent = new RegisterSchemaRequest();
        schemaContent.setSchema(schema);

        given().log().all().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST)
                .body(objectMapper.writeValueAsString(schemaContent))
                .post("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200).extract()
                .as(SchemaId.class);

        given().when().contentType(ContentTypes.JSON).body(backward)
                .put("/ccompat/v7/config/{subject}", subject).then().statusCode(200)
                .body("compatibility", equalTo(CompatibilityLevel.BACKWARD.toString()));

        given().when().get("/ccompat/v7/config/{subject}", subject).then().statusCode(200)
                .body("compatibilityLevel", equalTo(CompatibilityLevel.BACKWARD.toString()));
    }

    @Test
    public void testDefaultToGlobalConfig() throws Exception {
        ConfigUpdateRequest backward = new ConfigUpdateRequest();
        backward.setCompatibility(CompatibilityLevel.BACKWARD.name());

        // Set global config to BACKWARD
        given().when().contentType(ContentTypes.JSON).body(backward).put("/ccompat/v7/config").then()
                .statusCode(200).body("compatibility", equalTo(CompatibilityLevel.BACKWARD.toString()));

        // Create a subject
        var subject = TestUtils.generateSubject();
        var schema = "{\"type\" : \"string\"}";
        var objectMapper = new ObjectMapper();
        var schemaContent = new RegisterSchemaRequest();
        schemaContent.setSchema(schema);
        given().log().all().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST)
                .body(objectMapper.writeValueAsString(schemaContent))
                .post("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200).extract()
                .as(SchemaId.class);

        // Query the subject's config with defaultToGlobal=true (should be BACKWARD)
        given().when().queryParam("defaultToGlobal", true).get("/ccompat/v7/config/{subject}", subject).then()
                .statusCode(200).body("compatibilityLevel", equalTo(CompatibilityLevel.BACKWARD.toString()));

        // Query the subject's config with defaultToGlobal=false (should be 404 with error code 40408)
        // This matches Confluent Schema Registry behavior
        given().when().queryParam("defaultToGlobal", false).get("/ccompat/v7/config/{subject}", subject)
                .then().statusCode(404)
                .body("error_code", equalTo(40408));

        // Query the subject's config with defaultToGlobal not set at all (should be 404 with error code 40408)
        // defaultToGlobal defaults to false
        given().when().get("/ccompat/v7/config/{subject}", subject).then().statusCode(404)
                .body("error_code", equalTo(40408));
    }

    @Test
    public void testDefaultToGlobalWithGlobalConfigChange() throws Exception {
        // This test verifies the fix for the issue where changing global config
        // would not be reflected correctly with defaultToGlobal=false

        var subject = TestUtils.generateSubject();
        var schema = "{\"type\" : \"string\"}";
        var objectMapper = new ObjectMapper();
        var schemaContent = new RegisterSchemaRequest();
        schemaContent.setSchema(schema);
        
        // Register a schema for the subject
        given().log().all().when().contentType(ContentTypes.COMPAT_SCHEMA_REGISTRY_STABLE_LATEST)
                .body(objectMapper.writeValueAsString(schemaContent))
                .post("/ccompat/v7/subjects/{subject}/versions", subject).then().statusCode(200).extract()
                .as(SchemaId.class);

        // With no global or subject config, defaultToGlobal=false should return 404
        given().when().queryParam("defaultToGlobal", false).get("/ccompat/v7/config/{subject}", subject)
                .then().statusCode(404)
                .body("error_code", equalTo(40408));

        // Set global config to FULL
        ConfigUpdateRequest full = new ConfigUpdateRequest();
        full.setCompatibility(CompatibilityLevel.FULL.name());
        given().when().contentType(ContentTypes.JSON).body(full).put("/ccompat/v7/config").then()
                .statusCode(200).body("compatibility", equalTo(CompatibilityLevel.FULL.toString()));

        // defaultToGlobal=false should still return 404 (not FULL, not any configured default)
        given().when().queryParam("defaultToGlobal", false).get("/ccompat/v7/config/{subject}", subject)
                .then().statusCode(404)
                .body("error_code", equalTo(40408));

        // defaultToGlobal=true should return FULL (the global setting)
        given().when().queryParam("defaultToGlobal", true).get("/ccompat/v7/config/{subject}", subject).then()
                .statusCode(200).body("compatibilityLevel", equalTo(CompatibilityLevel.FULL.toString()));

        // Now set a subject-level config
        ConfigUpdateRequest backward = new ConfigUpdateRequest();
        backward.setCompatibility(CompatibilityLevel.BACKWARD.name());
        given().when().contentType(ContentTypes.JSON).body(backward)
                .put("/ccompat/v7/config/{subject}", subject).then().statusCode(200)
                .body("compatibility", equalTo(CompatibilityLevel.BACKWARD.toString()));

        // Now defaultToGlobal=false should return the subject-level config (BACKWARD)
        given().when().queryParam("defaultToGlobal", false).get("/ccompat/v7/config/{subject}", subject)
                .then().statusCode(200)
                .body("compatibilityLevel", equalTo(CompatibilityLevel.BACKWARD.toString()));

        // And defaultToGlobal=true should also return the subject-level config (BACKWARD)
        given().when().queryParam("defaultToGlobal", true).get("/ccompat/v7/config/{subject}", subject).then()
                .statusCode(200).body("compatibilityLevel", equalTo(CompatibilityLevel.BACKWARD.toString()));
    }

}
