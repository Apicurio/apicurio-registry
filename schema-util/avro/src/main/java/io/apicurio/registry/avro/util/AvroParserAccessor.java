package io.apicurio.registry.avro.util;

import io.apicurio.registry.content.TypedContent;
import org.apache.avro.AvroRuntimeException;
import org.apache.avro.Schema;
import org.apache.avro.SchemaParseException;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single construction point for {@link Schema.Parser} instances, mirroring the role that
 * {@code DocumentBuilderAccessor} and {@code SchemaFactoryAccessor} play for the XML and XSD types. Every
 * Avro parser used by the registry should be obtained here so that parser hardening lives in exactly one
 * place instead of being duplicated across every call site.
 * <p>
 * Unlike the XML and XSD accessors, this class deliberately does <em>not</em> cache the parser in a
 * {@link ThreadLocal}. {@link Schema.Parser} accumulates the named types it has seen and carries them into
 * subsequent {@code parse()} calls on the same instance — behaviour that
 * {@link #newParser(Map)} depends on. A shared or thread-cached parser would therefore leak type
 * definitions between unrelated schemas, letting a schema that references a type it never declares parse
 * successfully because an earlier, unrelated parse happened to define that name. Each caller gets a fresh
 * instance; only the configuration is shared.
 */
public final class AvroParserAccessor {

    private AvroParserAccessor() {
    }

    /**
     * @return a new, hardened parser with no named types pre-registered.
     */
    public static Schema.Parser newParser() {
        return configure(new Schema.Parser());
    }

    /**
     * Returns a new parser seeded with the given referenced schemas, so that the named types they declare are
     * already known by the time the referring schema is parsed. Without this, a schema that references
     * another artifact fails to parse at all.
     * <p>
     * References may depend on one another and the map imposes no ordering, so the ones that fail are
     * re-attempted until a full pass resolves nothing further. Anything still unresolved is left to the
     * caller's own parse, which reports the offending type name.
     * <p>
     * A reference that is well-formed on its own but still cannot be added once all the other types have
     * resolved is a conflict, not an ordering problem: typically two references declaring the same
     * fully-qualified type with different definitions. It is reported instead of leaving the parser with
     * whichever definition happened to be parsed first (#10766).
     *
     * @param resolvedReferences the content of the artifacts referenced by the schema, keyed by reference
     *            name. May be empty or null.
     * @return a new, hardened parser with the resolvable references already registered.
     * @throws SchemaParseException if a reference conflicts with the types declared by the others.
     */
    public static Schema.Parser newParser(Map<String, TypedContent> resolvedReferences) {
        Schema.Parser parser = newParser();
        if (resolvedReferences == null || resolvedReferences.isEmpty()) {
            return parser;
        }

        Map<String, String> pending = new LinkedHashMap<>(resolvedReferences.size());
        resolvedReferences.forEach((name, referencedContent) -> pending.put(name,
                referencedContent.getContent().content()));
        // References that failed while being read, not while resolving the types they use, in the last pass.
        Map<String, SchemaParseException> unreadable = new LinkedHashMap<>();
        boolean progressed = true;
        while (progressed && !pending.isEmpty()) {
            progressed = false;
            unreadable.clear();
            Iterator<Map.Entry<String, String>> iter = pending.entrySet().iterator();
            while (iter.hasNext()) {
                Map.Entry<String, String> reference = iter.next();
                try {
                    parser.parse(reference.getValue());
                    iter.remove();
                    progressed = true;
                } catch (SchemaParseException e) {
                    // Usually a conflict with a type another reference declares. But Avro also reports an
                    // identical definition as a redefinition while the first one is still waiting for a type
                    // that is parsed later, so this is judged only once no pass makes progress.
                    unreadable.put(reference.getKey(), e);
                } catch (AvroRuntimeException e) {
                    // Uses a type declared by another reference that is not parsed yet: retried on the next
                    // pass.
                }
            }
        }

        // With a type still unresolved, every later parse fails anyway and reports it, and a redefinition
        // reported against an unresolved definition proves nothing.
        if (!unreadable.isEmpty() && allTypesResolve(parser)) {
            for (Map.Entry<String, SchemaParseException> failure : unreadable.entrySet()) {
                // A reference that is malformed on its own is left to the caller's parse to report, as
                // before.
                if (isWellFormedOnItsOwn(pending.get(failure.getKey()))) {
                    SchemaParseException conflict = new SchemaParseException(
                            "Referenced schema '" + failure.getKey()
                                    + "' cannot be combined with the other referenced schemas: "
                                    + failure.getValue().getMessage());
                    conflict.initCause(failure.getValue());
                    throw conflict;
                }
            }
        }
        return parser;
    }

    /**
     * @return whether every type the parser holds is fully resolved. Parsing any schema makes Avro resolve
     *         all the types the parser holds, so a schema that declares nothing is enough to check it.
     */
    private static boolean allTypesResolve(Schema.Parser parser) {
        try {
            parser.parse("\"null\"");
            return true;
        } catch (AvroRuntimeException e) {
            return false;
        }
    }

    /**
     * @return {@code false} only if the schema cannot be read even in isolation. Failing to resolve a type
     *         that another reference declares does not count: Avro reports that as an
     *         {@link AvroRuntimeException} other than {@link SchemaParseException}.
     */
    private static boolean isWellFormedOnItsOwn(String schema) {
        try {
            newParser().parse(schema);
            return true;
        } catch (SchemaParseException e) {
            return false;
        } catch (AvroRuntimeException e) {
            return true;
        }
    }

    /**
     * Applies the registry's parser hardening. This is the single place to add future restrictions, for
     * example a nesting-depth limit to bound stack usage on deeply nested schemas.
     * <p>
     * The settings applied here match the Avro library defaults, so this method is behaviour preserving. They
     * are set explicitly so that the registry's posture is stated at one site and cannot be loosened by a
     * change of default in a future Avro release.
     * <p>
     * Do not take Avro's own documentation as the authority on the {@code validateDefaults} default: in the
     * pinned Avro 1.12.1, {@code Schema.java:1432} initialises the field to {@code true} while the
     * {@code getValidateDefaults()} javadoc at {@code Schema.java:1480} claims "False by default". The
     * initialiser is what runs, and it was confirmed against the pinned version rather than the docs, so
     * passing {@code true} here changes nothing today. {@code AvroParserAccessorTest} pins the expected
     * value so a future Avro upgrade that really does flip the default fails loudly instead of silently
     * relaxing validation.
     * <p>
     * Name validation is fixed at construction time in Avro 1.12 ({@code Schema.Parser} holds it in a final
     * field and exposes no setter), so the strict default is inherited from the no-argument constructor
     * above.
     */
    private static Schema.Parser configure(Schema.Parser parser) {
        parser.setValidateDefaults(true);
        return parser;
    }
}
