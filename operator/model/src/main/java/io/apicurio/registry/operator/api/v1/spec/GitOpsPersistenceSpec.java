package io.apicurio.registry.operator.api.v1.spec;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonDeserializer.None;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;
import static com.fasterxml.jackson.annotation.Nulls.SKIP;
import static lombok.AccessLevel.PRIVATE;

@JsonDeserialize(using = None.class)
@JsonInclude(NON_NULL)
@JsonPropertyOrder({ "existingClaim", "size", "storageClassName", "managePermissions" })
@NoArgsConstructor
@AllArgsConstructor(access = PRIVATE)
@SuperBuilder(toBuilder = true)
@Getter
@Setter
@EqualsAndHashCode
@ToString
public class GitOpsPersistenceSpec {

    @JsonProperty("existingClaim")
    @JsonPropertyDescription("""
            Name of an existing PersistentVolumeClaim to use for the GitOps repository volume, \
            instead of the default emptyDir. Takes precedence over `size` and `storageClassName`, \
            which are ignored when this is set, and the operator does not create a \
            PersistentVolumeClaim itself. \
            Recommended for push mode to keep its data when the pod is replaced (a rollout, a node \
            drain, or an eviction all delete an emptyDir). Only valid with a single replica and \
            without autoscaling.""")
    @JsonSetter(nulls = SKIP)
    private String existingClaim;

    @JsonProperty("size")
    @JsonPropertyDescription("""
            Size of the PersistentVolumeClaim the operator creates for the GitOps repository \
            volume, for example `10Gi`. Ignored when `existingClaim` is set. Only valid with a \
            single replica and without autoscaling.""")
    @JsonSetter(nulls = SKIP)
    private String size;

    @JsonProperty("storageClassName")
    @JsonPropertyDescription("""
            Storage class for the PersistentVolumeClaim the operator creates for the GitOps \
            repository volume. Ignored when `existingClaim` is set. If unset, the cluster's \
            default storage class is used.""")
    @JsonSetter(nulls = SKIP)
    private String storageClassName;

    @JsonProperty("managePermissions")
    @JsonPropertyDescription("""
            Whether the operator sets `fsGroup: 0` on the pod's `securityContext` so a freshly \
            provisioned PersistentVolumeClaim is writable by the non-root GitOps sync sidecar \
            (a fresh PVC is typically root-owned by the CSI driver, which otherwise blocks the \
            sidecar from creating its git repository on it). Defaults to `true`. Set to `false` \
            on a CSI driver that doesn't support `fsGroup`, and apply an equivalent fix yourself, \
            for example an `initContainer` running `chown -R :0 /repos && chmod -R g+rwX /repos` \
            as root, added via `podTemplateSpec`.""")
    @JsonSetter(nulls = SKIP)
    private Boolean managePermissions;
}
