package io.apicurio.registry.agents.content.extract;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.extract.StructuredElement;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentContentExtractionTest {

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void extractsModelMetadataAndSearchElements(boolean yaml, boolean streamed) {
        String document = yaml ? """
                modelId: test-model
                provider: test-provider
                input:
                  properties:
                    prompt:
                      type: string
                output:
                  properties:
                    answer:
                      type: string
                """ : """
                {"modelId":"test-model","provider":"test-provider",
                 "input":{"properties":{"prompt":{"type":"string"}}},
                 "output":{"properties":{"answer":{"type":"string"}}}}
                """;
        if (streamed) {
            // Exceed the stream buffer to catch truncation during parser fallback.
            document += " ".repeat(9000);
        }
        ContentHandle content = createContent(document, streamed);

        var metadata = new ModelSchemaContentExtractor().extract(content);
        assertNotNull(metadata);
        assertEquals("test-model", metadata.getName());
        assertEquals("test-provider", metadata.getDescription());
        assertEquals(document, content.content());
        ContentHandle structuredContent = createContent(document, streamed);
        assertEquals(Set.of(new StructuredElement("modelid", "test-model"),
                        new StructuredElement("provider", "test-provider"),
                        new StructuredElement("inputproperty", "prompt"),
                        new StructuredElement("outputproperty", "answer")),
                new HashSet<>(new ModelSchemaStructuredContentExtractor().extract(structuredContent)));
        assertEquals(document, structuredContent.content());
    }

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void extractsPromptMetadataAndSearchElements(boolean yaml, boolean streamed) {
        String document = yaml ? """
                templateId: greeting
                description: A greeting
                template: Hello {{name}}
                variables:
                  name:
                    type: string
                outputSchema:
                  properties:
                    message:
                      type: string
                """ : """
                {"templateId":"greeting","description":"A greeting","template":"Hello {{name}}",
                 "variables":{"name":{"type":"string"}},
                 "outputSchema":{"properties":{"message":{"type":"string"}}}}
                """;
        if (streamed) {
            // Exceed the stream buffer to catch truncation during parser fallback.
            document += " ".repeat(9000);
        }
        ContentHandle content = createContent(document, streamed);

        var metadata = new PromptTemplateContentExtractor().extract(content);
        assertNotNull(metadata);
        assertEquals("greeting", metadata.getName());
        assertEquals("A greeting", metadata.getDescription());
        assertEquals(document, content.content());
        ContentHandle structuredContent = createContent(document, streamed);
        assertEquals(Set.of(new StructuredElement("templateid", "greeting"),
                        new StructuredElement("variable", "name"),
                        new StructuredElement("outputproperty", "message")),
                new HashSet<>(new PromptTemplateStructuredContentExtractor().extract(structuredContent)));
        assertEquals(document, structuredContent.content());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{broken", "key: [unterminated"})
    void malformedContentDoesNotProduceMetadataOrSearchElements(String document) {
        ContentHandle content = ContentHandle.create(document);
        assertNull(new ModelSchemaContentExtractor().extract(content));
        assertNull(new PromptTemplateContentExtractor().extract(content));
        assertTrue(new ModelSchemaStructuredContentExtractor().extract(content).isEmpty());
        assertTrue(new PromptTemplateStructuredContentExtractor().extract(content).isEmpty());
    }

    private ContentHandle createContent(String document, boolean streamed) {
        return streamed
                ? ContentHandle.create(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8)))
                : ContentHandle.create(document);
    }
}
