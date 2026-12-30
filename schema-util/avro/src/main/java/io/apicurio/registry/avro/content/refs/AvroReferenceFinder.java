package io.apicurio.registry.avro.content.refs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.content.refs.ExternalReference;
import io.apicurio.registry.content.refs.ReferenceFinder;
import io.apicurio.registry.content.refs.ReferenceFinderException;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * An Apache Avro implementation of a reference finder.
 */
public class AvroReferenceFinder implements ReferenceFinder {

    private static final ObjectMapper mapper = new ObjectMapper();

    private static final Set<String> PRIMITIVE_TYPES = Set.of("null", "boolean", "int", "long", "float",
            "double", "bytes", "string");

    /**
     * @see io.apicurio.registry.content.refs.ReferenceFinder#findExternalReferences(TypedContent)
     */
    @Override
    public Set<ExternalReference> findExternalReferences(TypedContent content) {
        try {
            JsonNode tree = mapper.readTree(content.getContent().content());
            Set<String> externalTypes = new HashSet<>();
            Set<String> internalTypes = new HashSet<>();
            String rootNamespace = extractNamespace(tree);
            findExternalTypesIn(tree, internalTypes, externalTypes, rootNamespace);
            return externalTypes.stream().map(type -> new ExternalReference(type))
                    .collect(Collectors.toSet());
        } catch (Exception e) {
            throw new ReferenceFinderException("Error finding external references in an Avro file.", e);
        }
    }

    /**
     * Extracts the namespace from a schema node if present.
     *
     * @param schema The schema node
     * @return The namespace or null if not present
     */
    private static String extractNamespace(JsonNode schema) {
        if (schema != null && schema.isObject() && schema.has("namespace")
                && !schema.get("namespace").isNull()) {
            return schema.get("namespace").asText();
        }
        return null;
    }

    /**
     * Qualifies a type name with the given namespace if it's a relative name.
     * According to the Avro specification, a simple name (without dots) should be
     * qualified with the enclosing namespace.
     *
     * @param typeName  The type name to qualify
     * @param namespace The current namespace context
     * @return The fully qualified type name
     */
    private static String qualifyTypeName(String typeName, String namespace) {
        // If the type name contains a dot, it's already fully qualified
        if (typeName.contains(".")) {
            return typeName;
        }
        // If we have a namespace, qualify the relative name
        if (namespace != null && !namespace.isEmpty()) {
            return namespace + "." + typeName;
        }
        // No namespace context, return as-is
        return typeName;
    }

    private static void addExternalType(String type, Set<String> internalTypes, Set<String> externalTypes,
                                        String namespace) {
        if (!PRIMITIVE_TYPES.contains(type)) {
            // Qualify the type name with the current namespace if it's a relative name
            String qualifiedType = qualifyTypeName(type, namespace);
            if (!internalTypes.contains(qualifiedType)) {
                externalTypes.add(qualifiedType);
            }
        }
    }

    private static void findExternalTypesInRecord(JsonNode schema,
                                                  Set<String> internalTypes,
                                                  Set<String> externalTypes,
                                                  String namespace) {
        // Records can define their own namespace, which becomes the enclosing namespace
        // for nested types according to Avro specification
        // A dotted name is a full name: its namespace is the part before the last dot, and any
        // namespace attribute is ignored
        String recordName = schema.get("name").asText();
        int lastDot = recordName.lastIndexOf('.');
        String recordNamespace = lastDot > 0 ? recordName.substring(0, lastDot) : extractNamespace(schema);
        String effectiveNamespace = recordNamespace != null ? recordNamespace : namespace;
        JsonNode fieldsNode = schema.get("fields");
        if (fieldsNode != null && fieldsNode.isArray()) {
            ArrayNode fields = (ArrayNode) fieldsNode;
            fields.forEach(fieldNode -> {
                findExternalTypesIn(fieldNode, internalTypes, externalTypes, effectiveNamespace);
            });
        }
        String qualifiedType = qualifyTypeName(recordName, effectiveNamespace);
        internalTypes.add(qualifiedType);
        externalTypes.remove(qualifiedType);
    }

    private static void findExternalTypesIn(JsonNode schema,
                                            Set<String> internalTypes,
                                            Set<String> externalTypes,
                                            String namespace) {
        // Null check
        if (schema == null || schema.isNull()) {
            return;
        }

        // Handle primitive/external types
        if (schema.isTextual()) {
            addExternalType(schema.asText(), internalTypes, externalTypes, namespace);
        }

        // Handle unions
        else if (schema.isArray()) {
            ArrayNode schemas = (ArrayNode) schema;
            schemas.forEach(s -> findExternalTypesIn(s, internalTypes, externalTypes, namespace));
        }

        // Handle records
        else if (schema.isObject() && schema.has("type") && schema.get("type").isTextual()) {
            String type = schema.get("type").asText();
            switch (type) {
                case "record" -> findExternalTypesInRecord(schema, internalTypes, externalTypes, namespace);
                case "array" -> {
                    JsonNode items = schema.get("items");
                    findExternalTypesIn(items, internalTypes, externalTypes, namespace);
                }
                case "map" -> {
                    JsonNode values = schema.get("values");
                    findExternalTypesIn(values, internalTypes, externalTypes, namespace);
                }
                case "enum", "fixed" -> {
                    String typeNamespace = extractNamespace(schema);
                    String effectiveNamespace = typeNamespace != null ? typeNamespace : namespace;
                    String typeName = schema.get("name").asText();
                    String qualifiedType = qualifyTypeName(typeName, effectiveNamespace);
                    internalTypes.add(qualifiedType);
                    externalTypes.remove(qualifiedType);
                }
                default -> findExternalTypesIn(schema.get("type"), internalTypes, externalTypes, namespace);
            }
        }

        // If the schema has a "type" property that is not textual, process the type (object or array)
        else if (schema.isObject() && schema.has("type") && !schema.get("type").isTextual()) {
            findExternalTypesIn(schema.get("type"), internalTypes, externalTypes, namespace);
        }
    }

}
