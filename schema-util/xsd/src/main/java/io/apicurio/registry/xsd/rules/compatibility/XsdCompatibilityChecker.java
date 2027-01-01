package io.apicurio.registry.xsd.rules.compatibility;

import io.apicurio.registry.content.TypedContent;
import io.apicurio.registry.rules.compatibility.AbstractCompatibilityChecker;
import io.apicurio.registry.rules.compatibility.SimpleCompatibilityDifference;
import io.apicurio.registry.rules.violation.UnprocessableSchemaException;
import io.apicurio.registry.xml.util.DocumentBuilderAccessor;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * XSD Compatibility Checker that validates schema evolution according to standard compatibility rules.
 * 
 * Compatibility Rules:
 * - BACKWARD: Old data must be readable by new schema (L(old) ⊆ L(new))
 * - FORWARD: New data must be readable by old schema (L(new) ⊆ L(old))
 * - FULL: Both backward and forward compatible
 * - TRANSITIVE: Rules apply to all historical versions, not just the latest
 */
public class XsdCompatibilityChecker extends AbstractCompatibilityChecker<SimpleCompatibilityDifference> {

    private static final String WAS_REMOVED = "' was removed";
    private static final String ELEMENT_PREFIX = "Element '";
    private static final String TYPE_PREFIX = "Type '";

    private static final String XSD_NS = "http://www.w3.org/2001/XMLSchema";
    private static final String ATTRIBUTE_LABEL = "Attribute '";
    private static final Set<String> CONTENT_CONTAINERS = Set.of("sequence", "choice", "all",
            "complexContent", "simpleContent", "extension", "restriction");

    @Override
    protected Set<SimpleCompatibilityDifference> isBackwardsCompatibleWith(String existing, String proposed,
            Map<String, TypedContent> resolvedReferences) {
        try {
            Document existingDoc = parseXsd(existing);
            Document proposedDoc = parseXsd(proposed);

            XsdSchema existingSchema = new XsdSchema(existingDoc);
            XsdSchema proposedSchema = new XsdSchema(proposedDoc);

            Set<SimpleCompatibilityDifference> incompatibilities = new HashSet<>();
            
            // Check for breaking changes in backward compatibility
            checkElementsBackwardCompatibility(existingSchema, proposedSchema, incompatibilities);
            checkAttributesBackwardCompatibility(existingSchema, proposedSchema, incompatibilities);
            checkTypesBackwardCompatibility(existingSchema, proposedSchema, incompatibilities);
            
            return incompatibilities;
        } catch (Exception ex) {
            throw new UnprocessableSchemaException(
                    "Could not execute compatibility rule on invalid XSD schema", ex);
        }
    }

    private Document parseXsd(String xsdContent) throws Exception {
        ByteArrayInputStream stream = new ByteArrayInputStream(xsdContent.getBytes(StandardCharsets.UTF_8));
        return DocumentBuilderAccessor.getDocumentBuilder().parse(stream);
    }

    /**
     * Check backward compatibility for elements
     */
    private void checkElementsBackwardCompatibility(XsdSchema existing, XsdSchema proposed,
            Set<SimpleCompatibilityDifference> incompatibilities) {
        // Check that all existing required elements are still present in proposed
        for (XsdElement existingElement : existing.getElements()) {
            XsdElement proposedElement = proposed.getElement(existingElement.getPath());
            
            if (proposedElement == null) {
                // Element was removed - this is backward incompatible even if optional
                // because old data may have this element
                incompatibilities.add(new SimpleCompatibilityDifference(
                    ELEMENT_PREFIX + existingElement.getName() + WAS_REMOVED,
                    existingElement.getPath()
                ));
            } else {
                // Element exists in both schemas, check for incompatible changes
                checkElementChanges(existingElement, proposedElement, incompatibilities);
            }
        }
        
        // Check for new required elements in proposed (backward incompatible)
        for (XsdElement proposedElement : proposed.getElements()) {
            XsdElement existingElement = existing.getElement(proposedElement.getPath());
            if (existingElement == null && proposedElement.isRequired()
                    && existing.hasScope(proposedElement.getScope())) {
                incompatibilities.add(new SimpleCompatibilityDifference(
                    "New required element '" + proposedElement.getName() + "' was added",
                    proposedElement.getPath()
                ));
            }
        }
    }

    private void checkElementChanges(XsdElement existing, XsdElement proposed,
            Set<SimpleCompatibilityDifference> incompatibilities) {
        String elementPath = existing.getPath();
        
        // Check if minOccurs increased (making it more restrictive)
        if (proposed.getMinOccurs() > existing.getMinOccurs()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                ELEMENT_PREFIX + existing.getName() + "' minOccurs increased from " +
                existing.getMinOccurs() + " to " + proposed.getMinOccurs(),
                elementPath
            ));
        }
        
        // Check if maxOccurs decreased (making it more restrictive)
        if (existing.getMaxOccurs() != -1 && proposed.getMaxOccurs() != -1 &&
            proposed.getMaxOccurs() < existing.getMaxOccurs()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                ELEMENT_PREFIX + existing.getName() + "' maxOccurs decreased from " +
                existing.getMaxOccurs() + " to " + proposed.getMaxOccurs(),
                elementPath
            ));
        } else if (existing.getMaxOccurs() == -1 && proposed.getMaxOccurs() != -1) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                ELEMENT_PREFIX + existing.getName() + "' maxOccurs changed from unbounded to " +
                proposed.getMaxOccurs(),
                elementPath
            ));
        }
        
        // Check type compatibility (narrowing)
        if (!isTypeCompatible(existing.getType(), proposed.getType(), false)) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                ELEMENT_PREFIX + existing.getName() + "' type changed from " +
                existing.getType() + " to " + proposed.getType() + " in an incompatible way",
                elementPath
            ));
        }
        
        // Check if nillable was removed
        if (existing.isNillable() && !proposed.isNillable()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                ELEMENT_PREFIX + existing.getName() + "' is no longer nillable",
                elementPath
            ));
        }
    }

    /**
     * Check backward compatibility for attributes
     */
    private void checkAttributesBackwardCompatibility(XsdSchema existing, XsdSchema proposed,
            Set<SimpleCompatibilityDifference> incompatibilities) {
        for (XsdAttribute existingAttr : existing.getAttributes()) {
            XsdAttribute proposedAttr = proposed.getAttribute(existingAttr.getPath());
            
            if (proposedAttr == null) {
                // Attribute was removed - backward incompatible even if optional
                // because old data may have this attribute
                incompatibilities.add(new SimpleCompatibilityDifference(
                    ATTRIBUTE_LABEL + existingAttr.getName() + WAS_REMOVED,
                    existingAttr.getPath()
                ));
            } else {
                checkAttributeChanges(existingAttr, proposedAttr, incompatibilities);
            }
        }
        
        // Check for new required attributes in proposed (backward incompatible)
        for (XsdAttribute proposedAttr : proposed.getAttributes()) {
            XsdAttribute existingAttr = existing.getAttribute(proposedAttr.getPath());
            if (existingAttr == null && proposedAttr.isRequired()
                    && existing.hasScope(proposedAttr.getScope())) {
                incompatibilities.add(new SimpleCompatibilityDifference(
                    "New required attribute '" + proposedAttr.getName() + "' was added",
                    proposedAttr.getPath()
                ));
            }
        }
    }

    private void checkAttributeChanges(XsdAttribute existing, XsdAttribute proposed,
            Set<SimpleCompatibilityDifference> incompatibilities) {
        String attrPath = existing.getPath();
        
        // Check if optional became required (making it more restrictive)
        if (!existing.isRequired() && proposed.isRequired()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                ATTRIBUTE_LABEL + existing.getName() + "' changed from optional to required",
                attrPath
            ));
        }

        // Check if required became optional - this is OK for backward
        
        // Check type compatibility
        if (!isTypeCompatible(existing.getType(), proposed.getType(), false)) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                ATTRIBUTE_LABEL + existing.getName() + "' type changed from " +
                existing.getType() + " to " + proposed.getType() + " in an incompatible way",
                attrPath
            ));
        }
    }

    /**
     * Check backward compatibility for types
     */
    private void checkTypesBackwardCompatibility(XsdSchema existing, XsdSchema proposed,
            Set<SimpleCompatibilityDifference> incompatibilities) {
        for (XsdType existingType : existing.getTypes()) {
            XsdType proposedType = proposed.getType(existingType.getPath());
            
            if (proposedType == null) {
                incompatibilities.add(new SimpleCompatibilityDifference(
                    TYPE_PREFIX + existingType.getDisplayName() + WAS_REMOVED,
                    existingType.getPath()
                ));
            } else {
                checkTypeChanges(existingType, proposedType, incompatibilities);
            }
        }
    }

    private void checkTypeChanges(XsdType existing, XsdType proposed,
            Set<SimpleCompatibilityDifference> incompatibilities) {
        String typePath = existing.getPath();
        String typeName = existing.getDisplayName();

        if (!Objects.equals(existing.getBase(), proposed.getBase())
                && (existing.getBase() != null || proposed.getRestriction() != null)) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                TYPE_PREFIX + typeName + "' base type changed from " + existing.getBase() + " to "
                + proposed.getBase(), typePath));
        }

        // Check restriction changes, including limits that did not exist before
        if (proposed.getRestriction() != null) {
            XsdRestriction existingRestriction = existing.getRestriction() != null
                    ? existing.getRestriction() : new XsdRestriction();
            checkAddedLimits(typeName, existingRestriction, proposed.getRestriction(),
                incompatibilities, typePath);
            checkRestrictionChanges(typeName, existingRestriction,
                proposed.getRestriction(), incompatibilities, typePath);
        }

        // Check enumeration changes
        if (existing.getEnumerationValues().isEmpty() && !proposed.getEnumerationValues().isEmpty()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                TYPE_PREFIX + typeName + "' enumeration was added", typePath));
        } else if (!existing.getEnumerationValues().isEmpty()) {
            checkEnumerationChanges(typeName, existing.getEnumerationValues(),
                proposed.getEnumerationValues(), incompatibilities, typePath);
        }
    }

    private void checkAddedLimits(String typeName, XsdRestriction existing, XsdRestriction proposed,
            Set<SimpleCompatibilityDifference> incompatibilities, String context) {
        List<String> added = new ArrayList<>();
        if (existing.getMinInclusive() == null && proposed.getMinInclusive() != null) {
            added.add("minInclusive");
        }
        if (existing.getMaxInclusive() == null && proposed.getMaxInclusive() != null) {
            added.add("maxInclusive");
        }
        if (existing.getMinLength() == null && proposed.getMinLength() != null
                && proposed.getMinLength() > 0) {
            added.add("minLength");
        }
        if (existing.getMaxLength() == null && proposed.getMaxLength() != null) {
            added.add("maxLength");
        }
        if (existing.getPattern() == null && proposed.getPattern() != null) {
            added.add("pattern");
        }
        for (String facet : added) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                TYPE_PREFIX + typeName + "' " + facet + " limit was added", context));
        }
    }

    private void checkRestrictionChanges(String typeName, XsdRestriction existing,
            XsdRestriction proposed, Set<SimpleCompatibilityDifference> incompatibilities, String context) {
        // Check if numeric ranges were tightened
        if (existing.getMinInclusive() != null && proposed.getMinInclusive() != null) {
            if (compareNumeric(proposed.getMinInclusive(), existing.getMinInclusive()) > 0) {
                incompatibilities.add(new SimpleCompatibilityDifference(
                    TYPE_PREFIX + typeName + "' minInclusive increased from " +
                    existing.getMinInclusive() + " to " + proposed.getMinInclusive(),
                    context
                ));
            }
        }
        
        if (existing.getMaxInclusive() != null && proposed.getMaxInclusive() != null) {
            if (compareNumeric(proposed.getMaxInclusive(), existing.getMaxInclusive()) < 0) {
                incompatibilities.add(new SimpleCompatibilityDifference(
                    TYPE_PREFIX + typeName + "' maxInclusive decreased from " +
                    existing.getMaxInclusive() + " to " + proposed.getMaxInclusive(),
                    context
                ));
            }
        }
        
        // Check if minLength increased
        if (proposed.getMinLength() != null && existing.getMinLength() != null &&
            proposed.getMinLength() > existing.getMinLength()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                TYPE_PREFIX + typeName + "' minLength increased from " +
                existing.getMinLength() + " to " + proposed.getMinLength(),
                context
            ));
        }
        
        // Check if maxLength decreased
        if (proposed.getMaxLength() != null && existing.getMaxLength() != null &&
            proposed.getMaxLength() < existing.getMaxLength()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                TYPE_PREFIX + typeName + "' maxLength decreased from " +
                existing.getMaxLength() + " to " + proposed.getMaxLength(),
                context
            ));
        }
        
        // Check if pattern was tightened
        if (existing.getPattern() != null && proposed.getPattern() != null &&
            !existing.getPattern().equals(proposed.getPattern())) {
            // Pattern change is incompatible unless we can prove new pattern is broader
            incompatibilities.add(new SimpleCompatibilityDifference(
                TYPE_PREFIX + typeName + "' pattern changed from '" +
                existing.getPattern() + "' to '" + proposed.getPattern() + "'",
                context
            ));
        }
    }

    private void checkEnumerationChanges(String typeName, Set<String> existingValues,
            Set<String> proposedValues, Set<SimpleCompatibilityDifference> incompatibilities, String context) {
        // For backward compatibility, removing enum values is a problem
        Set<String> removedValues = new HashSet<>(existingValues);
        removedValues.removeAll(proposedValues);
        
        if (!removedValues.isEmpty()) {
            incompatibilities.add(new SimpleCompatibilityDifference(
                TYPE_PREFIX + typeName + "' enumeration values removed: " +
                String.join(", ", removedValues),
                context
            ));
        }
    }

    private boolean isTypeCompatible(String existingType, String proposedType, boolean strict) {
        if (existingType.equals(proposedType)) {
            return true;
        }
        
        // Check if proposed type is a broader version of existing type
        // This is a simplified check - a full implementation would need type hierarchy analysis
        return false;
    }

    private int compareNumeric(String val1, String val2) {
        try {
            BigDecimal bd1 = new BigDecimal(val1);
            BigDecimal bd2 = new BigDecimal(val2);
            return bd1.compareTo(bd2);
        } catch (NumberFormatException e) {
            return val1.compareTo(val2);
        }
    }

    private static boolean isTypeDefinition(Element element) {
        return "simpleType".equals(element.getLocalName()) || "complexType".equals(element.getLocalName());
    }

    private static List<Element> childElements(Element parent) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) {
                result.add(child);
            }
        }
        return result;
    }

    /**
     * Internal representation of an XSD schema
     */
    private static class XsdSchema {
        private final Document document;
        private final Map<String, XsdElement> elements = new HashMap<>();
        private final Map<String, XsdAttribute> attributes = new HashMap<>();
        private final Map<String, XsdType> types = new HashMap<>();

        public XsdSchema(Document document) {
            this.document = document;
            parseSchema();
        }

        private void parseSchema() {
            for (Element child : childElements(document.getDocumentElement())) {
                String localName = child.getLocalName();

                if ("element".equals(localName)) {
                    addElement(child, "");
                } else if ("attribute".equals(localName)) {
                    addAttribute(child, "");
                } else if (isTypeDefinition(child) && child.hasAttribute("name")) {
                    addType(child, "/type[" + child.getAttribute("name") + "]");
                }
            }
        }

        /*
         * Declarations are keyed by their position (scope) in the schema, so that equally named
         * declarations in different types do not overwrite each other.
         */
        private void addElement(Element element, String scope) {
            if (!element.hasAttribute("name")) {
                return;
            }
            String path = scope + "/element[" + element.getAttribute("name") + "]";
            elements.put(path, parseElement(element, scope, path));
            for (Element child : childElements(element)) {
                if (isTypeDefinition(child)) {
                    addType(child, path);
                }
            }
        }

        private void addAttribute(Element element, String scope) {
            if (!element.hasAttribute("name")) {
                return;
            }
            String path = scope + "/attribute[" + element.getAttribute("name") + "]";
            attributes.put(path, parseAttribute(element, path));
            for (Element child : childElements(element)) {
                if ("simpleType".equals(child.getLocalName())) {
                    addType(child, path);
                }
            }
        }

        private void addType(Element element, String path) {
            types.put(path, parseType(element, path));
            parseTypeContent(element, path);
        }

        private void parseTypeContent(Element container, String scope) {
            for (Element child : childElements(container)) {
                String localName = child.getLocalName();

                if ("element".equals(localName)) {
                    addElement(child, scope);
                } else if ("attribute".equals(localName)) {
                    addAttribute(child, scope);
                } else if (CONTENT_CONTAINERS.contains(localName)) {
                    parseTypeContent(child, scope);
                }
            }
        }

        private XsdElement parseElement(Element element, String scope, String path) {
            String name = element.getAttribute("name");
            String type = element.getAttribute("type");
            int minOccurs = parseOccurs(element.getAttribute("minOccurs"), 1);
            int maxOccurs = parseOccurs(element.getAttribute("maxOccurs"), 1);
            boolean nillable = "true".equals(element.getAttribute("nillable"));
            
            return new XsdElement(name, scope, path, type, minOccurs, maxOccurs, nillable);
        }

        private XsdAttribute parseAttribute(Element element, String path) {
            String name = element.getAttribute("name");
            String type = element.getAttribute("type");
            String use = element.getAttribute("use");
            boolean required = "required".equals(use);
            
            return new XsdAttribute(name, path.substring(0, path.lastIndexOf("/attribute[")), path, type, required);
        }

        private XsdType parseType(Element element, String path) {
            XsdType type = new XsdType(element.getAttribute("name"), path);

            // Only look at this type's own derivation, not at those of nested inline types
            Element owner = element;
            for (Element child : childElements(element)) {
                if ("simpleContent".equals(child.getLocalName())
                        || "complexContent".equals(child.getLocalName())) {
                    owner = child;
                }
            }
            for (Element derivation : childElements(owner)) {
                String localName = derivation.getLocalName();
                if ("restriction".equals(localName) || "extension".equals(localName)) {
                    type.setBase(derivation.getAttribute("base"));
                }
                if ("restriction".equals(localName)) {
                    type.setRestriction(parseRestriction(derivation));
                    addEnumerationValues(derivation, type);
                }
            }
            if ("simpleType".equals(element.getLocalName())) {
                addEnumerationValues(element, type);
            }

            return type;
        }

        private void addEnumerationValues(Element container, XsdType type) {
            NodeList enumerations = "restriction".equals(container.getLocalName())
                    ? container.getChildNodes()
                    : container.getElementsByTagNameNS(XSD_NS, "enumeration");
            for (int i = 0; i < enumerations.getLength(); i++) {
                Node node = enumerations.item(i);
                if (node instanceof Element && "enumeration".equals(node.getLocalName())) {
                    // An empty string is a legal enumeration value
                    type.addEnumerationValue(((Element) node).getAttribute("value"));
                }
            }
        }

        private XsdRestriction parseRestriction(Element restriction) {
            XsdRestriction xsdRestriction = new XsdRestriction();
            
            NodeList children = restriction.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node child = children.item(i);
                if (child.getNodeType() != Node.ELEMENT_NODE) {
                    continue;
                }
                
                Element element = (Element) child;
                String localName = element.getLocalName();
                String value = element.getAttribute("value");
                
                switch (localName) {
                    case "minInclusive":
                        xsdRestriction.setMinInclusive(value);
                        break;
                    case "maxInclusive":
                        xsdRestriction.setMaxInclusive(value);
                        break;
                    case "minLength":
                        xsdRestriction.setMinLength(Integer.parseInt(value));
                        break;
                    case "maxLength":
                        xsdRestriction.setMaxLength(Integer.parseInt(value));
                        break;
                    case "pattern":
                        xsdRestriction.setPattern(value);
                        break;
                }
            }
            
            return xsdRestriction;
        }

        private int parseOccurs(String value, int defaultValue) {
            if (value == null || value.isEmpty()) {
                return defaultValue;
            }
            if ("unbounded".equals(value)) {
                return -1;
            }
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }

        public Collection<XsdElement> getElements() {
            return elements.values();
        }

        /* True if the containing declaration exists, i.e. old documents can contain it. */
        public boolean hasScope(String scope) {
            return scope.isEmpty() || types.containsKey(scope) || elements.containsKey(scope);
        }

        public XsdElement getElement(String path) {
            return elements.get(path);
        }

        public Collection<XsdAttribute> getAttributes() {
            return attributes.values();
        }

        public XsdAttribute getAttribute(String path) {
            return attributes.get(path);
        }

        public Collection<XsdType> getTypes() {
            return types.values();
        }

        public XsdType getType(String path) {
            return types.get(path);
        }
    }

    private static class XsdElement {
        private final String name;
        private final String type;
        private final int minOccurs;
        private final int maxOccurs;
        private final boolean nillable;

        private final String scope;
        private final String path;

        public XsdElement(String name, String scope, String path, String type, int minOccurs, int maxOccurs, boolean nillable) {
            this.name = name;
            this.scope = scope;
            this.path = path;
            this.type = type;
            this.minOccurs = minOccurs;
            this.maxOccurs = maxOccurs;
            this.nillable = nillable;
        }

        public String getName() {
            return name;
        }

        public String getScope() {
            return scope;
        }

        public String getPath() {
            return path;
        }

        public String getType() {
            return type;
        }

        public int getMinOccurs() {
            return minOccurs;
        }

        public int getMaxOccurs() {
            return maxOccurs;
        }

        public boolean isRequired() {
            return minOccurs > 0;
        }

        public boolean isNillable() {
            return nillable;
        }
    }

    private static class XsdAttribute {
        private final String name;
        private final String type;
        private final boolean required;

        private final String scope;
        private final String path;

        public XsdAttribute(String name, String scope, String path, String type, boolean required) {
            this.name = name;
            this.scope = scope;
            this.path = path;
            this.type = type;
            this.required = required;
        }

        public String getName() {
            return name;
        }

        public String getScope() {
            return scope;
        }

        public String getPath() {
            return path;
        }

        public String getType() {
            return type;
        }

        public boolean isRequired() {
            return required;
        }
    }

    private static class XsdType {
        private final String name;
        private XsdRestriction restriction;
        private final Set<String> enumerationValues = new HashSet<>();

        private final String path;
        private String base;

        public XsdType(String name, String path) {
            this.name = name;
            this.path = path;
        }

        public String getPath() {
            return path;
        }

        /* Inline types have no name, so they are identified by their position. */
        public String getDisplayName() {
            return name.isEmpty() ? path : name;
        }

        public String getBase() {
            return base;
        }

        public void setBase(String base) {
            this.base = base;
        }

        public String getName() {
            return name;
        }

        public XsdRestriction getRestriction() {
            return restriction;
        }

        public void setRestriction(XsdRestriction restriction) {
            this.restriction = restriction;
        }

        public Set<String> getEnumerationValues() {
            return enumerationValues;
        }

        public void addEnumerationValue(String value) {
            enumerationValues.add(value);
        }
    }

    private static class XsdRestriction {
        private String minInclusive;
        private String maxInclusive;
        private Integer minLength;
        private Integer maxLength;
        private String pattern;

        public String getMinInclusive() {
            return minInclusive;
        }

        public void setMinInclusive(String minInclusive) {
            this.minInclusive = minInclusive;
        }

        public String getMaxInclusive() {
            return maxInclusive;
        }

        public void setMaxInclusive(String maxInclusive) {
            this.maxInclusive = maxInclusive;
        }

        public Integer getMinLength() {
            return minLength;
        }

        public void setMinLength(Integer minLength) {
            this.minLength = minLength;
        }

        public Integer getMaxLength() {
            return maxLength;
        }

        public void setMaxLength(Integer maxLength) {
            this.maxLength = maxLength;
        }

        public String getPattern() {
            return pattern;
        }

        public void setPattern(String pattern) {
            this.pattern = pattern;
        }
    }
}
