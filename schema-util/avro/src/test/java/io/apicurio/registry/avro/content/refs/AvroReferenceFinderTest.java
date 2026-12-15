package io.apicurio.registry.avro.content.refs;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.content.refs.ExternalReference;
import io.apicurio.registry.types.ContentTypes;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests for {@link AvroReferenceFinder}.
 */
class AvroReferenceFinderTest {

    /**
     * The record name is a full name, so its namespace is "com.example" and the "namespace" attribute is
     * ignored (Avro specification, "Names"). The nested Address is therefore com.example.Address.
     */
    private static final String DOTTED_NAME_SCHEMA = "{\"type\":\"record\",\"name\":\"com.example.Order\","
            + "\"namespace\":\"com.ignored\",\"fields\":["
            + "{\"name\":\"tradeKey\",\"type\":\"TradeKey\"},"
            + "{\"name\":\"shippingAddress\",\"type\":{\"type\":\"record\",\"name\":\"Address\","
            + "\"fields\":[{\"name\":\"street\",\"type\":\"string\"}]}},"
            + "{\"name\":\"billingAddress\",\"type\":\"com.example.Address\"}]}";

    @Test
    void dottedRecordNameSetsNamespaceOfNestedTypesAndReferences() {
        TypedContent content = TypedContent.create(ContentHandle.create(DOTTED_NAME_SCHEMA),
                ContentTypes.APPLICATION_JSON);

        Set<ExternalReference> references = new AvroReferenceFinder().findExternalReferences(content);

        assertEquals(Set.of(new ExternalReference("com.example.TradeKey")), references);
    }
}
