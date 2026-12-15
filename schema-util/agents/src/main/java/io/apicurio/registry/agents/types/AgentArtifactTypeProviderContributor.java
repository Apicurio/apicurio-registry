package io.apicurio.registry.agents.types;

import io.apicurio.registry.agents.content.AgentCardContentAccepter;
import io.apicurio.registry.agents.content.McpServerContentAccepter;
import io.apicurio.registry.agents.content.McpToolContentAccepter;
import io.apicurio.registry.agents.content.ModelSchemaContentAccepter;
import io.apicurio.registry.agents.content.PromptTemplateContentAccepter;
import io.apicurio.registry.agents.content.SkillContentAccepter;
import io.apicurio.registry.agents.content.canon.SkillContentCanonicalizer;
import io.apicurio.registry.agents.content.dereference.ModelSchemaDereferencer;
import io.apicurio.registry.agents.content.dereference.PromptTemplateDereferencer;
import io.apicurio.registry.agents.content.extract.AgentCardContentExtractor;
import io.apicurio.registry.agents.content.extract.AgentCardStructuredContentExtractor;
import io.apicurio.registry.agents.content.extract.McpServerContentExtractor;
import io.apicurio.registry.agents.content.extract.McpServerStructuredContentExtractor;
import io.apicurio.registry.agents.content.extract.McpToolContentExtractor;
import io.apicurio.registry.agents.content.extract.McpToolStructuredContentExtractor;
import io.apicurio.registry.agents.content.extract.ModelSchemaContentExtractor;
import io.apicurio.registry.agents.content.extract.ModelSchemaStructuredContentExtractor;
import io.apicurio.registry.agents.content.extract.PromptTemplateContentExtractor;
import io.apicurio.registry.agents.content.extract.PromptTemplateStructuredContentExtractor;
import io.apicurio.registry.agents.content.extract.SkillContentExtractor;
import io.apicurio.registry.agents.content.extract.SkillNameResolver;
import io.apicurio.registry.agents.content.extract.SkillStructuredContentExtractor;
import io.apicurio.registry.agents.content.refs.ModelSchemaReferenceFinder;
import io.apicurio.registry.agents.content.refs.PromptTemplateReferenceFinder;
import io.apicurio.registry.agents.rules.compatibility.AgentCardCompatibilityChecker;
import io.apicurio.registry.agents.rules.compatibility.McpServerCompatibilityChecker;
import io.apicurio.registry.agents.rules.compatibility.McpToolCompatibilityChecker;
import io.apicurio.registry.agents.rules.compatibility.ModelSchemaCompatibilityChecker;
import io.apicurio.registry.agents.rules.compatibility.PromptTemplateCompatibilityChecker;
import io.apicurio.registry.agents.rules.compatibility.SkillCompatibilityChecker;
import io.apicurio.registry.agents.rules.validity.AgentCardContentValidator;
import io.apicurio.registry.agents.rules.validity.McpServerContentValidator;
import io.apicurio.registry.agents.rules.validity.McpToolContentValidator;
import io.apicurio.registry.agents.rules.validity.ModelSchemaContentValidator;
import io.apicurio.registry.agents.rules.validity.PromptTemplateContentValidator;
import io.apicurio.registry.agents.rules.validity.SkillContentValidator;
import io.apicurio.registry.content.canon.YamlContentCanonicalizer;
import io.apicurio.registry.json.content.canon.JsonContentCanonicalizer;
import io.apicurio.registry.types.ArtifactType;
import io.apicurio.registry.types.ContentTypes;
import io.apicurio.registry.types.provider.ArtifactTypeProviderContributor;
import io.apicurio.registry.types.provider.ProviderConfig;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Contributes the AI/agent artifact types (AGENT_CARD, MCP_TOOL, MCP_SERVER, MODEL_SCHEMA, PROMPT_TEMPLATE,
 * SKILL) to the
 * standard artifact type registry. Discovered through {@link java.util.ServiceLoader}.
 */
public class AgentArtifactTypeProviderContributor implements ArtifactTypeProviderContributor {

    @Override
    public Map<String, ProviderConfig> getProviderConfigs() {
        Map<String, ProviderConfig> providers = new LinkedHashMap<>();
        providers.put(ArtifactType.AGENT_CARD, new ProviderConfig.Builder()
                .contentTypes(Set.of(ContentTypes.APPLICATION_JSON))
                .accepter(AgentCardContentAccepter::new)
                .compatibilityChecker(AgentCardCompatibilityChecker::new)
                .canonicalizer(JsonContentCanonicalizer::new)
                .validator(AgentCardContentValidator::new)
                .extractor(AgentCardContentExtractor::new)
                .structuredContentExtractor(AgentCardStructuredContentExtractor::new)
                .build());
        providers.put(ArtifactType.MCP_TOOL, new ProviderConfig.Builder()
                .contentTypes(Set.of(ContentTypes.APPLICATION_JSON))
                .accepter(McpToolContentAccepter::new)
                .compatibilityChecker(McpToolCompatibilityChecker::new)
                .canonicalizer(JsonContentCanonicalizer::new)
                .validator(McpToolContentValidator::new)
                .extractor(McpToolContentExtractor::new)
                .structuredContentExtractor(McpToolStructuredContentExtractor::new)
                .build());
        providers.put(ArtifactType.MCP_SERVER, new ProviderConfig.Builder()
                .contentTypes(Set.of(ContentTypes.APPLICATION_JSON))
                .accepter(McpServerContentAccepter::new)
                .canonicalizer(JsonContentCanonicalizer::new)
                .validator(McpServerContentValidator::new)
                .compatibilityChecker(McpServerCompatibilityChecker::new)
                .extractor(McpServerContentExtractor::new)
                .structuredContentExtractor(McpServerStructuredContentExtractor::new)
                .build());
        providers.put(ArtifactType.MODEL_SCHEMA, new ProviderConfig.Builder()
                .contentTypes(Set.of(ContentTypes.APPLICATION_JSON, ContentTypes.APPLICATION_YAML))
                .accepter(ModelSchemaContentAccepter::new)
                .compatibilityChecker(ModelSchemaCompatibilityChecker::new)
                .canonicalizer(JsonContentCanonicalizer::new)
                .validator(ModelSchemaContentValidator::new)
                .extractor(ModelSchemaContentExtractor::new)
                .dereferencer(ModelSchemaDereferencer::new)
                .referenceFinder(ModelSchemaReferenceFinder::new)
                .structuredContentExtractor(ModelSchemaStructuredContentExtractor::new)
                .supportsReferencesWithContext(true)
                .build());
        providers.put(ArtifactType.PROMPT_TEMPLATE, new ProviderConfig.Builder()
                .contentTypes(Set.of(ContentTypes.APPLICATION_JSON, ContentTypes.APPLICATION_YAML,
                        ContentTypes.TEXT_PROMPT_TEMPLATE))
                .accepter(PromptTemplateContentAccepter::new)
                .compatibilityChecker(PromptTemplateCompatibilityChecker::new)
                .canonicalizer(YamlContentCanonicalizer::new)
                .validator(PromptTemplateContentValidator::new)
                .extractor(PromptTemplateContentExtractor::new)
                .dereferencer(PromptTemplateDereferencer::new)
                .referenceFinder(PromptTemplateReferenceFinder::new)
                .structuredContentExtractor(PromptTemplateStructuredContentExtractor::new)
                .supportsReferencesWithContext(true)
                .build());
        // The Agent Skills specification requires 'name' to match the skill directory; in the registry the
        // artifact ID plays that role.
        providers.put(ArtifactType.SKILL, new ProviderConfig.Builder()
                .contentTypes(Set.of(ContentTypes.TEXT_MARKDOWN))
                .accepter(SkillContentAccepter::new)
                .compatibilityChecker(SkillCompatibilityChecker::new)
                .canonicalizer(SkillContentCanonicalizer::new)
                .validator(SkillContentValidator::new)
                .extractor(SkillContentExtractor::new)
                .structuredContentExtractor(SkillStructuredContentExtractor::new)
                .contentNameResolver(SkillNameResolver::new)
                .build());
        return providers;
    }
}
