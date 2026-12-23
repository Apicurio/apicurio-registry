package io.apicurio.registry.storage.impl.polling;

import io.apicurio.registry.content.ContentHandle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeterministicIdGeneratorTest {

    @Test
    void generatedIdsAreStableAndInRange() {
        // Same inputs produce same outputs
        long id1 = DeterministicIdGenerator.contentId(ContentHandle.create("hello"));
        long id2 = DeterministicIdGenerator.contentId(ContentHandle.create("hello"));
        assertEquals(id1, id2);

        long gid1 = DeterministicIdGenerator.globalId("g", "a", "1");
        long gid2 = DeterministicIdGenerator.globalId("g", "a", "1");
        assertEquals(gid1, gid2);

        // Different inputs produce different outputs
        long id3 = DeterministicIdGenerator.contentId(ContentHandle.create("world"));
        assertNotEquals(id1, id3);

        long gid3 = DeterministicIdGenerator.globalId("g", "a", "2");
        assertNotEquals(gid1, gid3);

        // All IDs are in the upper half of positive longs
        for (long id : new long[]{id1, id3, gid1, gid3}) {
            assertTrue(id >= DeterministicIdGenerator.GENERATED_ID_MIN,
                    "ID " + id + " should be >= " + DeterministicIdGenerator.GENERATED_ID_MIN);
            assertTrue(id > 0, "ID should be positive");
        }
    }

    /**
     * Pins the actual generated values for a fixed set of inputs, not just that the same input
     * keeps producing the same output. These IDs are what serializers embed into every message
     * they produce with {@code apicurio.polling-storage.deterministic-ids-enabled} (the default)
     * -- once a message exists with one of them inside it, the ID has to keep resolving to the
     * same content indefinitely. A change in this test's expected values for an existing input
     * means the generator now computes different IDs than before, which is a breaking change for
     * every message already produced with the old ones. Do not update these expected values to
     * make a failing test pass without first reading "Deterministic ID stability" in
     * docs/dev/compatibility.md and confirming a deliberate, versioned algorithm change, not an
     * incidental side effect of something else (for example, a Jackson/SnakeYAML version bump
     * changing {@code ContentTypeUtil.yamlToJson()}'s output -- contentId is computed on its
     * output for most file types, not on the caller's original bytes; see
     * {@code AbstractPollingDataSourceManager.processVersionContent()}).
     */
    @Test
    void generatedIdsMatchPinnedValues() {
        assertEquals(7850422563324863246L,
                DeterministicIdGenerator.contentId(ContentHandle.create("hello")));
        assertEquals(5219289759600458575L,
                DeterministicIdGenerator.contentId(ContentHandle.create("world")));
        assertEquals(7183457195969485844L,
                DeterministicIdGenerator.contentId(ContentHandle.create("")));
        assertEquals(4709284715084216877L,
                DeterministicIdGenerator.contentId(ContentHandle.create("{\"a\":1}")));

        assertEquals(6743833636767076051L,
                DeterministicIdGenerator.globalId("g", "a", "1"));
        assertEquals(6508922238807610981L,
                DeterministicIdGenerator.globalId("default", "person", "1"));
    }
}
