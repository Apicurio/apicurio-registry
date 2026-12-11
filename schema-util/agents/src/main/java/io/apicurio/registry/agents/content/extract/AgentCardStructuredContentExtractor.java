package io.apicurio.registry.agents.content.extract;

import io.apicurio.registry.content.extract.StructuredContentExtractor;
import io.apicurio.registry.content.extract.StructuredElement;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

import io.apicurio.registry.agents.signature.SignerIdentity;
import io.apicurio.registry.content.ContentHandle;

/**
 * Extracts structured elements from A2A Agent Card content for search indexing. Parses the Agent Card JSON
 * and extracts skills, capabilities, protocol bindings, security schemes, tags, and modes.
 * <p>
 * It also indexes, as kind {@code signer}, the {@code kid} each signature in {@code signatures[]} claims
 * in its protected header and, as kind {@code signer-jku}, the claimed signer identity
 * ({@link SignerIdentity}, {@code <jku>#<kid>}) of each signature whose protected header names a
 * {@code jku}. Signatures verified with a configured key set name no {@code jku}, so they can only be
 * found by {@code kid}. Claims are only lookup keys: they say nothing about whether a signature verifies,
 * or with which key set, which is decided when the card is read.
 * </p>
 */
public class AgentCardStructuredContentExtractor implements StructuredContentExtractor {

    private static final Logger log = LoggerFactory.getLogger(AgentCardStructuredContentExtractor.class);

    private static final String PROTOCOL_BINDING = "protocolBinding";
    private static final String PROTOCOL_VERSION = "protocolVersion";

    /** Kind of the {@code kid} each signature claims. */
    public static final String SIGNER_KIND = "signer";

    /** Kind of the {@code <jku>#<kid>} identity each signature naming a {@code jku} claims. */
    public static final String SIGNER_JKU_KIND = "signer-jku";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public List<StructuredElement> extract(ContentHandle content) {
        try {
            JsonNode root = objectMapper.readTree(content.content());
            List<StructuredElement> elements = new ArrayList<>();

            extractSkills(root, elements);
            extractCapabilities(root, elements);
            extractInputModes(root, elements);
            extractOutputModes(root, elements);
            extractProtocolBindings(root, elements);
            extractSecuritySchemeTypes(root, elements);
            extractTags(root, elements);
            extractProtocolVersion(root, elements);
            extractClaimedSigners(root, elements);

            return elements;
        } catch (Exception e) {
            log.debug("Failed to extract structured content from Agent Card: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    private void extractSkills(JsonNode root, List<StructuredElement> elements) {
        JsonNode skills = root.path("skills");
        if (!skills.isMissingNode() && skills.isArray()) {
            for (JsonNode skill : skills) {
                if (skill.has("id") && skill.get("id").isTextual()) {
                    elements.add(new StructuredElement("skill", skill.get("id").asText()));
                }
            }
        }
    }

    private void extractCapabilities(JsonNode root, List<StructuredElement> elements) {
        JsonNode capabilities = root.path("capabilities");
        if (!capabilities.isMissingNode() && capabilities.isObject()) {
            capabilities.fields().forEachRemaining(entry -> {
                if (entry.getValue().isBoolean() && entry.getValue().asBoolean()) {
                    elements.add(new StructuredElement("capability", entry.getKey()));
                }
            });
        }
    }

    private void extractInputModes(JsonNode root, List<StructuredElement> elements) {
        JsonNode inputModes = root.path("defaultInputModes");
        if (!inputModes.isMissingNode() && inputModes.isArray()) {
            for (JsonNode mode : inputModes) {
                if (mode.isTextual()) {
                    elements.add(new StructuredElement("inputmode", mode.asText()));
                }
            }
        }
    }

    private void extractOutputModes(JsonNode root, List<StructuredElement> elements) {
        JsonNode outputModes = root.path("defaultOutputModes");
        if (!outputModes.isMissingNode() && outputModes.isArray()) {
            for (JsonNode mode : outputModes) {
                if (mode.isTextual()) {
                    elements.add(new StructuredElement("outputmode", mode.asText()));
                }
            }
        }
    }

    private void extractProtocolBindings(JsonNode root, List<StructuredElement> elements) {
        JsonNode interfaces = root.path("supportedInterfaces");
        if (!interfaces.isMissingNode() && interfaces.isArray()) {
            for (JsonNode iface : interfaces) {
                addTextualField(iface, PROTOCOL_BINDING, "protocolbinding", elements);
                addTextualField(iface, PROTOCOL_VERSION, "protocolversion", elements);
                addTextualField(iface, "url", "url", elements);
            }
        }
    }

    private void addTextualField(JsonNode node, String field, String elementKind,
            List<StructuredElement> elements) {
        if (node.has(field) && node.get(field).isTextual()) {
            elements.add(new StructuredElement(elementKind, node.get(field).asText()));
        }
    }

    private void extractSecuritySchemeTypes(JsonNode root, List<StructuredElement> elements) {
        JsonNode schemes = root.path("securitySchemes");
        if (!schemes.isMissingNode() && schemes.isObject()) {
            schemes.fieldNames().forEachRemaining(name ->
                    elements.add(new StructuredElement("securityscheme", name)));
        }
    }

    private void extractProtocolVersion(JsonNode root, List<StructuredElement> elements) {
        JsonNode version = root.path(PROTOCOL_VERSION);
        if (!version.isMissingNode() && version.isTextual()) {
            elements.add(new StructuredElement("protocolversion", version.asText()));
        }
    }

    private void extractClaimedSigners(JsonNode root, List<StructuredElement> elements) {
        JsonNode signatures = root.path("signatures");
        if (!signatures.isArray()) {
            return;
        }
        Set<String> seenKids = new HashSet<>();
        Set<String> seenJkuSigners = new HashSet<>();
        for (JsonNode signature : signatures) {
            JsonNode header = protectedHeader(signature.path("protected"));
            JsonNode kidNode = header.path("kid");
            if (!kidNode.isTextual() || kidNode.textValue().isBlank()) {
                continue;
            }
            String kid = kidNode.textValue();
            if (seenKids.add(kid)) {
                elements.add(new StructuredElement(SIGNER_KIND, kid));
            }
            JsonNode jku = header.path("jku");
            if (jku.isTextual()) {
                String keySet = SignerIdentity.keySetId(jku.textValue());
                if (!keySet.isEmpty()) {
                    String signer = new SignerIdentity(keySet, kid).id();
                    if (seenJkuSigners.add(signer)) {
                        elements.add(new StructuredElement(SIGNER_JKU_KIND, signer));
                    }
                }
            }
        }
    }

    /**
     * @return the decoded base64url-encoded JWS protected header, or a missing node if it is malformed
     */
    private JsonNode protectedHeader(JsonNode protectedHeader) {
        if (!protectedHeader.isTextual()) {
            return MissingNode.getInstance();
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(protectedHeader.textValue());
            JsonNode header = objectMapper.readTree(new String(decoded, StandardCharsets.UTF_8));
            return header == null ? MissingNode.getInstance() : header;
        } catch (Exception e) {
            return MissingNode.getInstance();
        }
    }

    private void extractTags(JsonNode root, List<StructuredElement> elements) {
        JsonNode skills = root.path("skills");
        if (!skills.isMissingNode() && skills.isArray()) {
            Set<String> seen = new HashSet<>();
            for (JsonNode skill : skills) {
                extractSkillTags(skill, seen, elements);
            }
        }
    }

    private void extractSkillTags(JsonNode skill, Set<String> seen, List<StructuredElement> elements) {
        JsonNode tags = skill.path("tags");
        if (!tags.isMissingNode() && tags.isArray()) {
            for (JsonNode tag : tags) {
                if (tag.isTextual() && seen.add(tag.asText())) {
                    elements.add(new StructuredElement("tag", tag.asText()));
                }
            }
        }
    }
}
