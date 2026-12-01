package io.apicurio.registry.content.refs;

import io.apicurio.registry.content.ContentHandle;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.graphql.content.canon.GraphQLContentCanonicalizer;
import io.apicurio.registry.graphql.content.dereference.GraphQLContentDereferencer;
import io.apicurio.registry.graphql.content.refs.GraphQLReferenceFinder;
import io.apicurio.registry.types.ContentTypes;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Checks that the reference finder, dereferencer and canonicalizer agree on which lines are
 * <code>#import</code> directives, since they all rely on the same block-string tracking.
 */
public class GraphQLImportConsistencyTest {

    private static final String IMPORTED = "common-types.graphql";
    private static final String NOT_IMPORTED = "not-a-reference.graphql";
    private static final String URL = "https://registry.example.com/common-types";
    private static final TypedContent PROFILE = TypedContent
            .create(ContentHandle.create("type Profile { id: ID }"), ContentTypes.APPLICATION_GRAPHQL);

    static Stream<Arguments> documents() {
        return Stream.of(
                Arguments.of("triple quote in a comment", """
                        # Descriptions below use \""" block strings
                        #import "common-types.graphql"
                        type Query { a: Int }
                        """, Set.of(IMPORTED)),
                Arguments.of("escaped triple quote in a description", """
                        \"""
                        Wrap text in \\\""" to write a block string.
                        \"""
                        scalar Text

                        #import "common-types.graphql"
                        type Query { a: Int }
                        """, Set.of(IMPORTED)),
                Arguments.of("import-looking text after an escaped triple quote", """
                        \"""
                        Escaped delimiter: \\\"""
                        #import "not-a-reference.graphql"
                        \"""
                        type Query { a: Int }
                        """, Set.of()),
                Arguments.of("hash inside a single-line string", """
                        type Query { a(x: String = "#"): Int } \"""
                        #import "not-a-reference.graphql"
                        \"""
                        type Extra { b: Int }
                        """, Set.of()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documents")
    public void testFinderDereferencerAndCanonicalizerAgree(String name, String sdl, Set<String> expected) {
        TypedContent content = TypedContent.create(ContentHandle.create(sdl), ContentTypes.APPLICATION_GRAPHQL);

        Set<ExternalReference> refs = new GraphQLReferenceFinder().findExternalReferences(content);
        Assertions.assertEquals(expected.stream().map(ExternalReference::new).collect(Collectors.toSet()),
                refs);

        GraphQLContentDereferencer dereferencer = new GraphQLContentDereferencer();
        for (String file : Set.of(IMPORTED, NOT_IMPORTED)) {
            boolean isImport = expected.contains(file);
            Assertions.assertEquals(isImport,
                    dereferencer.dereference(content, Map.of(file, PROFILE)) != content,
                    "dereference of " + file);
            Assertions.assertEquals(isImport,
                    dereferencer.rewriteReferences(content, Map.of(file, URL)) != content,
                    "rewriteReferences of " + file);
        }

        // Content using the #import convention is returned as is; anything else is reprinted.
        TypedContent canonical = new GraphQLContentCanonicalizer().canonicalize(content, Map.of());
        Assertions.assertEquals(!expected.isEmpty(), canonical == content, "canonicalize");
    }
}
