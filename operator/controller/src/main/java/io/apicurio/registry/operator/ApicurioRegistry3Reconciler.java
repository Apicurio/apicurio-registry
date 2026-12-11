package io.apicurio.registry.operator;

import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.feat.ConsolePluginManager;
import io.apicurio.registry.operator.feat.TlsExpirationChecker;
import io.apicurio.registry.operator.resource.ActivationConditions;
import io.apicurio.registry.operator.resource.app.AppDeploymentResource;
import io.apicurio.registry.operator.resource.app.AppHorizontalPodAutoscalerResource;
import io.apicurio.registry.operator.resource.app.AppIngressResource;
import io.apicurio.registry.operator.resource.app.AppNetworkPolicyResource;
import io.apicurio.registry.operator.resource.app.AppPodDisruptionBudgetResource;
import io.apicurio.registry.operator.resource.app.AppRoleBindingResource;
import io.apicurio.registry.operator.resource.app.AppRoleResource;
import io.apicurio.registry.operator.resource.app.AppServiceAccountResource;
import io.apicurio.registry.operator.resource.app.AppServiceResource;
import io.apicurio.registry.operator.resource.app.GitOpsSshServiceResource;
import io.apicurio.registry.operator.resource.app.GitOpsValidateHmacSecretResource;
import io.apicurio.registry.operator.resource.app.GitOpsPersistentVolumeClaimResource;
import io.apicurio.registry.operator.resource.consoleplugin.ConsolePluginDeploymentResource;
import io.apicurio.registry.operator.resource.consoleplugin.ConsolePluginServiceResource;
import io.apicurio.registry.operator.resource.ui.UIDeploymentResource;
import io.apicurio.registry.operator.resource.ui.UIHorizontalPodAutoscalerResource;
import io.apicurio.registry.operator.resource.ui.UIIngressResource;
import io.apicurio.registry.operator.resource.ui.UINetworkPolicyResource;
import io.apicurio.registry.operator.resource.ui.UIPodDisruptionBudgetResource;
import io.apicurio.registry.operator.resource.ui.UIServiceResource;
import io.apicurio.registry.operator.status.OperatorErrorConditionManager;
import io.apicurio.registry.operator.status.StatusManager;
import io.apicurio.registry.operator.updater.IngressCRUpdater;
import io.apicurio.registry.operator.updater.KafkaSqlCRUpdater;
import io.apicurio.registry.operator.updater.SqlCRUpdater;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.DeleteControl;
import io.javaoperatorsdk.operator.api.reconciler.ErrorStatusUpdateControl;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import io.javaoperatorsdk.operator.api.reconciler.Workflow;
import io.javaoperatorsdk.operator.api.reconciler.dependent.Dependent;
import io.javaoperatorsdk.operator.processing.event.ResourceID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

import static io.apicurio.registry.operator.CRContext.deleteCRContext;
import static io.apicurio.registry.operator.resource.ActivationConditions.AppHorizontalPodAutoscalerActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.AppIngressActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.AppNetworkPolicyActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.AppPodDisruptionBudgetActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.GitOpsSshServiceActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.GitOpsValidateHmacSecretActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.GitOpsPersistentVolumeClaimActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.KubernetesOpsRoleActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.KubernetesOpsRoleBindingActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.KubernetesOpsServiceAccountActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.UIHorizontalPodAutoscalerActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.UIIngressActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.UINetworkPolicyActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.ConsolePluginDeploymentActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.ConsolePluginServiceActivationCondition;
import static io.apicurio.registry.operator.resource.ActivationConditions.UIPodDisruptionBudgetActivationCondition;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_DEPLOYMENT_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_HORIZONTAL_POD_AUTOSCALER_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_INGRESS_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_NETWORK_POLICY_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_POD_DISRUPTION_BUDGET_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_ROLE_BINDING_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_ROLE_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_SERVICE_ACCOUNT_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.APP_SERVICE_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.GITOPS_SSH_SERVICE_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.GITOPS_VALIDATE_HMAC_SECRET_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.GITOPS_PERSISTENT_VOLUME_CLAIM_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_DEPLOYMENT_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_HORIZONTAL_POD_AUTOSCALER_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_INGRESS_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_NETWORK_POLICY_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_POD_DISRUPTION_BUDGET_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.CONSOLE_PLUGIN_DEPLOYMENT_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.CONSOLE_PLUGIN_SERVICE_ID;
import static io.apicurio.registry.operator.resource.ResourceKey.UI_SERVICE_ID;
import static io.apicurio.registry.operator.status.OperatorErrorConditionManager.shouldIgnoreException;
import static io.apicurio.registry.operator.utils.Mapper.copy;

@Workflow(
        dependents = {
                // ===== Registry App
                @Dependent(
                        type = AppDeploymentResource.class,
                        name = APP_DEPLOYMENT_ID
                ),
                @Dependent(
                        type = AppServiceResource.class,
                        name = APP_SERVICE_ID,
                        dependsOn = {APP_DEPLOYMENT_ID}
                ),
                @Dependent(
                        type = AppIngressResource.class,
                        name = APP_INGRESS_ID,
                        dependsOn = {APP_SERVICE_ID},
                        activationCondition = AppIngressActivationCondition.class
                ),
                @Dependent(
                        type = AppPodDisruptionBudgetResource.class,
                        name = APP_POD_DISRUPTION_BUDGET_ID,
                        dependsOn = {APP_DEPLOYMENT_ID},
                        activationCondition = AppPodDisruptionBudgetActivationCondition.class
                ),
                @Dependent(
                        type = AppNetworkPolicyResource.class,
                        name = APP_NETWORK_POLICY_ID,
                        dependsOn = {APP_DEPLOYMENT_ID},
                        activationCondition = AppNetworkPolicyActivationCondition.class
                ),
                @Dependent(
                        type = AppHorizontalPodAutoscalerResource.class,
                        name = APP_HORIZONTAL_POD_AUTOSCALER_ID,
                        dependsOn = {APP_DEPLOYMENT_ID},
                        activationCondition = AppHorizontalPodAutoscalerActivationCondition.class
                ),
                // ===== GitOps SSH Service
                @Dependent(
                        type = GitOpsSshServiceResource.class,
                        name = GITOPS_SSH_SERVICE_ID,
                        dependsOn = {APP_DEPLOYMENT_ID},
                        activationCondition = GitOpsSshServiceActivationCondition.class
                ),
                // ===== GitOps validation HMAC secret
                @Dependent(
                        type = GitOpsValidateHmacSecretResource.class,
                        name = GITOPS_VALIDATE_HMAC_SECRET_ID,
                        activationCondition = GitOpsValidateHmacSecretActivationCondition.class
                ),
                // ===== GitOps persistent volume claim
                @Dependent(
                        type = GitOpsPersistentVolumeClaimResource.class,
                        name = GITOPS_PERSISTENT_VOLUME_CLAIM_ID,
                        activationCondition = GitOpsPersistentVolumeClaimActivationCondition.class
                ),
                // ===== KubernetesOps RBAC
                @Dependent(
                        type = AppServiceAccountResource.class,
                        name = APP_SERVICE_ACCOUNT_ID,
                        activationCondition = KubernetesOpsServiceAccountActivationCondition.class
                ),
                @Dependent(
                        type = AppRoleResource.class,
                        name = APP_ROLE_ID,
                        activationCondition = KubernetesOpsRoleActivationCondition.class
                ),
                @Dependent(
                        type = AppRoleBindingResource.class,
                        name = APP_ROLE_BINDING_ID,
                        dependsOn = {APP_SERVICE_ACCOUNT_ID, APP_ROLE_ID},
                        activationCondition = KubernetesOpsRoleBindingActivationCondition.class
                ),
                // ===== Registry UI
                @Dependent(
                        type = UIDeploymentResource.class,
                        name = UI_DEPLOYMENT_ID,
                        activationCondition = ActivationConditions.UIDeploymentActivationCondition.class
                ),
                @Dependent(
                        type = UIServiceResource.class,
                        name = UI_SERVICE_ID,
                        dependsOn = {UI_DEPLOYMENT_ID}
                ),
                @Dependent(
                        type = UIIngressResource.class,
                        name = UI_INGRESS_ID,
                        dependsOn = {UI_SERVICE_ID},
                        activationCondition = UIIngressActivationCondition.class
                ),
                @Dependent(
                        type = UIPodDisruptionBudgetResource.class,
                        name = UI_POD_DISRUPTION_BUDGET_ID,
                        dependsOn = {UI_DEPLOYMENT_ID},
                        activationCondition = UIPodDisruptionBudgetActivationCondition.class
                ),
                @Dependent(
                        type = UINetworkPolicyResource.class,
                        name = UI_NETWORK_POLICY_ID,
                        dependsOn = {UI_DEPLOYMENT_ID},
                        activationCondition = UINetworkPolicyActivationCondition.class
                ),
                @Dependent(
                        type = UIHorizontalPodAutoscalerResource.class,
                        name = UI_HORIZONTAL_POD_AUTOSCALER_ID,
                        dependsOn = {UI_DEPLOYMENT_ID},
                        activationCondition = UIHorizontalPodAutoscalerActivationCondition.class
                ),
                // ===== Console Plugin
                @Dependent(
                        type = ConsolePluginDeploymentResource.class,
                        name = CONSOLE_PLUGIN_DEPLOYMENT_ID,
                        activationCondition = ConsolePluginDeploymentActivationCondition.class
                ),
                @Dependent(
                        type = ConsolePluginServiceResource.class,
                        name = CONSOLE_PLUGIN_SERVICE_ID,
                        dependsOn = {CONSOLE_PLUGIN_DEPLOYMENT_ID},
                        activationCondition = ConsolePluginServiceActivationCondition.class
                )
        }
)
@ControllerConfiguration(
        name = "apicurioregistry3reconciler"
)
public class ApicurioRegistry3Reconciler implements Reconciler<ApicurioRegistry3>, Cleaner<ApicurioRegistry3> {

    private static final Logger log = LoggerFactory.getLogger(ApicurioRegistry3Reconciler.class);

    public UpdateControl<ApicurioRegistry3> reconcile(ApicurioRegistry3 primary,
                                                      Context<ApicurioRegistry3> context) {
        primary = copy(primary);

        log.trace("Reconciling Apicurio Registry: {}", primary);

        // Some of the fields in the CR have been deprecated and another fields should be used instead.
        // Operator will attempt to update the CR to use the newer fields if possible.
        // This has to be done first, so subsequent functionality can deal with new fields only.
        var update = IngressCRUpdater.update(primary);
        update = SqlCRUpdater.update(primary, context) || update;
        update = KafkaSqlCRUpdater.update(primary) || update;
        if (update) {
            return UpdateControl.patchResource(primary);
        }

        ConsolePluginManager.reconcileConsolePluginCR(context.getClient(), primary);

        TlsExpirationChecker.checkCertificates(primary, context);

        UpdateControl<ApicurioRegistry3> updateControl = UpdateControl.patchStatus(StatusManager.get(primary).applyStatus(primary, context));
        
        boolean hasTls = primary.getSpec().getApp().getTls() != null
                || (primary.getSpec().getApp().getIngress() != null
                        && primary.getSpec().getApp().getIngress().getTlsSecretName() != null);
        if (hasTls) {
            updateControl = updateControl.rescheduleAfter(24, TimeUnit.HOURS);
        }

        return updateControl;
    }

    @Override
    public ErrorStatusUpdateControl<ApicurioRegistry3> updateErrorStatus(ApicurioRegistry3 primary,
                                                                         Context<ApicurioRegistry3> context, Exception ex) {
        if (shouldIgnoreException(ex)) {
            log.warn("Exception was thrown during reconciliation of Apicurio Registry {}, but can be ignored: {}: {}",
                    ResourceID.fromResource(primary), ex.getClass().getCanonicalName(), ex.getMessage());
        } else {
            log.error("Exception was thrown during reconciliation of Apicurio Registry %s".formatted(ResourceID.fromResource(primary)), ex);
        }
        StatusManager.get(primary).getConditionManager(OperatorErrorConditionManager.class).recordException(ex);
        return ErrorStatusUpdateControl.patchStatus(StatusManager.get(primary).applyStatus(primary, context));
    }

    @Override
    public DeleteControl cleanup(ApicurioRegistry3 primary, Context<ApicurioRegistry3> context) {
        ConsolePluginManager.deleteConsolePluginCR(context.getClient(), primary);
        deleteCRContext(primary);
        StatusManager.clean(primary);
        return DeleteControl.defaultDelete();
    }
}
