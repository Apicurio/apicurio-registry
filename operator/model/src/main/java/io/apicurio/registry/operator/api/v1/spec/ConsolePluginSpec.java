package io.apicurio.registry.operator.api.v1.spec;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.JsonDeserializer.None;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

@JsonDeserialize(using = None.class)
@JsonInclude(NON_NULL)
@JsonPropertyOrder(alphabetic = true)
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Getter
@Setter
@EqualsAndHashCode
@ToString
public class ConsolePluginSpec {

    /**
     * Indicates whether the operator should deploy the OpenShift Console Plugin component. Defaults to
     * <code>false</code>. Requires operator-level opt-in
     * (<code>apicurio.operator.console-plugin.enabled=true</code>) and the CR to reside in an allowed
     * namespace.
     */
    @JsonProperty("enabled")
    @JsonPropertyDescription("""
            Indicates whether the operator should deploy the OpenShift Console Plugin component. \
            Defaults to `false`. Requires operator-level opt-in (`apicurio.operator.console-plugin.enabled=true`) \
            and the CR to reside in an allowed namespace (the operator's namespace by default).
            """)
    @JsonSetter(nulls = Nulls.SKIP)
    private Boolean enabled;
}
