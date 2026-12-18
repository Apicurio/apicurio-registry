package io.apicurio.registry.operator.it;

import io.apicurio.registry.operator.App;
import io.apicurio.registry.operator.OperatorException;
import io.apicurio.registry.operator.api.v1.ApicurioRegistry3;
import io.apicurio.registry.operator.resource.Labels;
import io.apicurio.registry.utils.Cell;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.ServiceAccount;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodCondition;
import io.fabric8.kubernetes.api.model.apps.Deployment;

import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.policy.v1.PodDisruptionBudget;
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBinding;
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBindingBuilder;
import io.fabric8.kubernetes.api.model.rbac.RoleBinding;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.apicurio.registry.operator.utils.OperatorTestContext;
import io.apicurio.registry.operator.utils.OperatorTestExtension;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.utils.Serialization;
import io.javaoperatorsdk.operator.processing.event.ResourceID;
import io.restassured.RestAssured;
import io.restassured.config.HttpClientConfig;
import jakarta.enterprise.inject.spi.CDI;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.apicurio.registry.operator.resource.Labels.getOperatorManagedLabels;
import static io.apicurio.registry.operator.utils.K8sCell.k8sCell;
import static io.apicurio.registry.operator.utils.Mapper.toYAML;
import static io.apicurio.registry.utils.Cell.cell;
import static java.time.Duration.ofSeconds;
import static java.util.Optional.ofNullable;
import static org.apache.http.params.CoreConnectionPNames.CONNECTION_TIMEOUT;
import static org.apache.http.params.CoreConnectionPNames.SO_TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.microprofile.config.ConfigProvider.getConfig;

@ExtendWith(OperatorTestExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class ITBase implements OperatorTestContext {

    private static final Logger log = LoggerFactory.getLogger(ITBase.class);

    public static final String DEPLOYMENT_TARGET = "test.operator.deployment-target";
    public static final String OPERATOR_DEPLOYMENT_PROP = "test.operator.deployment-type";
    public static final String INGRESS_HOST_PROP = "test.operator.ingress-host";
    public static final String INGRESS_SKIP_PROP = "test.operator.ingress-skip";
    public static final String REMOTE_DEBUG_PROP = "test.operator.remote-debug-enabled";
    public static final String GITOPS_PV_STORAGE_CLASS_PROP = "test.operator.gitops.pv.storage-class";
    public static final String CLEANUP = "test.operator.cleanup-enabled";
    public static final String CRD_FILE = "../model/target/classes/META-INF/fabric8/apicurioregistries3.registry.apicur.io-v1.yml";
    public static final String REMOTE_TESTS_INSTALL_FILE = "test.operator.install-file";

    public static final Duration POLL_INTERVAL_DURATION = ofSeconds(3);
    public static final Duration SHORT_DURATION = ofSeconds(
            Integer.getInteger("test.operator.timeout.short", 30));
    public static final Duration MEDIUM_DURATION = ofSeconds(
            Integer.getInteger("test.operator.timeout.medium", 120));
    public static final Duration LONG_DURATION = ofSeconds(
            Integer.getInteger("test.operator.timeout.long", 420));
    public static final Duration KAFKA_BROKER_READY_TIMEOUT = ofSeconds(
            Integer.getInteger("test.operator.timeout.kafka-broker", 600));
    public static final Duration KAFKA_REGISTRY_READY_TIMEOUT = ofSeconds(
            Integer.getInteger("test.operator.timeout.kafka-registry", 480));
    public static final Duration DATABASE_TIMEOUT = ofSeconds(
            Integer.getInteger("test.operator.timeout.database", 900));

    public enum OperatorDeployment {
        local, remote
    }

    protected OperatorDeployment operatorDeployment;
    protected KubernetesClient client;
    protected PodLogManager podLogManager;
    protected PortForwardManager portForwardManager;
    protected IngressManager ingressManager;
    protected String deploymentTarget;
    protected String namespace;
    protected boolean cleanup;
    private App app;
    protected JobManager jobManager;
    protected HostAliasManager hostAliasManager;

    @Override
    public KubernetesClient getClient() {
        return client;
    }

    @Override
    public String getNamespace() {
        return namespace;
    }

    static boolean isLocalDeployment() {
        return getConfig().getValue(OPERATOR_DEPLOYMENT_PROP, OperatorDeployment.class) == OperatorDeployment.local;
    }

    @BeforeAll
    public void before() throws Exception {
        operatorDeployment = getConfig().getValue(OPERATOR_DEPLOYMENT_PROP,
                OperatorDeployment.class);
        deploymentTarget = getConfig().getValue(DEPLOYMENT_TARGET, String.class);
        cleanup = getConfig().getValue(CLEANUP, Boolean.class);

        setDefaultAwaitilityTimings();
        configureRestAssured();
        namespace = calculateNamespace();
        client = createK8sClient(namespace);
        createNamespace(client, namespace);

        portForwardManager = new PortForwardManager(namespace);
        ingressManager = new IngressManager(client, namespace);
        podLogManager = new PodLogManager(client);
        hostAliasManager = new HostAliasManager(client);
        jobManager = new JobManager(client, hostAliasManager);

        if (operatorDeployment == OperatorDeployment.remote) {
            createTestResources();
        } else {
            createCRDs();
            startOperator();
        }
        startOperatorPodLog();
    }

    @BeforeEach
    public void beforeEach(TestInfo testInfo) {
        String testClassName = testInfo.getTestClass().map(c -> c.getSimpleName() + ".").orElse("");
        log.info("\n" +
                        "------- STARTING: {}{}\n" +
                        "------- Namespace: {}\n" +
                        "------- Mode: {}\n" +
                        "------- Deployment target: {}",
                testClassName, testInfo.getDisplayName(),
                namespace,
                ((operatorDeployment == OperatorDeployment.remote) ? "remote" : "local"),
                deploymentTarget);
        await().atMost(MEDIUM_DURATION).untilAsserted(() -> {
            assertThat(client.resources(ApicurioRegistry3.class).inNamespace(namespace)
                    .list().getItems()).isEmpty();
        });
    }

    protected void startOperatorPodLog() {
        if (operatorDeployment == OperatorDeployment.remote) {
            var operatorPod = waitOnOperatorPodReady();
            if (getConfig().getValue(REMOTE_DEBUG_PROP, Boolean.class)) {
                portForwardManager.startPodPortForward(operatorPod.getMetadata().getName(), 5005, 15005);
                log.info("Remote debugging enabled. Attach your debugger to port 15005.");
            }
            podLogManager.startPodLog(ResourceID.fromResource(operatorPod));
        } else {
            if (getConfig().getValue(REMOTE_DEBUG_PROP, Boolean.class)) {
                log.warn("Property {} has no effect on local deployment.", REMOTE_DEBUG_PROP);
            }
        }
    }

    protected void checkDeploymentExists(ApicurioRegistry3 primary, String component, int replicas) {
        await().atMost(LONG_DURATION).ignoreExceptions().untilAsserted(() -> {
            assertThat(client.apps().deployments()
                    .inNamespace(ofNullable(primary.getMetadata().getNamespace()).orElse(namespace))
                    .withName(primary.getMetadata().getName() + "-" + component + "-deployment").get()
                    .getStatus().getReadyReplicas()).isEqualTo(replicas);
        });
    }

    protected void checkDeploymentDoesNotExist(ApicurioRegistry3 primary, String component) {
        Runnable check = () -> {
            assertThat(client.apps().deployments()
                    .inNamespace(ofNullable(primary.getMetadata().getNamespace()).orElse(namespace))
                    .withName(primary.getMetadata().getName() + "-" + component + "-deployment").get())
                    .isNull();
        };
        await().during(ofSeconds(10)).atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(check::run);
        check.run();
    }

    protected void checkServiceExists(ApicurioRegistry3 primary, String component) {
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() -> {
            assertThat(client.services()
                    .inNamespace(ofNullable(primary.getMetadata().getNamespace()).orElse(namespace))
                    .withName(primary.getMetadata().getName() + "-" + component + "-service").get())
                    .isNotNull();
        });
    }

    protected void checkServiceDoesNotExist(ApicurioRegistry3 primary, String component) {
        Runnable check = () -> {
            assertThat(client.services()
                    .inNamespace(ofNullable(primary.getMetadata().getNamespace()).orElse(namespace))
                    .withName(primary.getMetadata().getName() + "-" + component + "-service").get()).isNull();
        };
        await().during(ofSeconds(10)).atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(check::run);
        check.run();
    }

    protected void checkIngressExists(ApicurioRegistry3 primary, String component) {
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() -> {
            assertThat(client.network().v1().ingresses()
                    .inNamespace(ofNullable(primary.getMetadata().getNamespace()).orElse(namespace))
                    .withName(primary.getMetadata().getName() + "-" + component + "-ingress").get())
                    .isNotNull();
        });
    }

    protected void checkIngressDoesNotExist(ApicurioRegistry3 primary, String component) {
        Runnable check = () -> {
            assertThat(client.network().v1().ingresses()
                    .inNamespace(ofNullable(primary.getMetadata().getNamespace()).orElse(namespace))
                    .withName(primary.getMetadata().getName() + "-" + component + "-ingress").get()).isNull();
        };
        await().during(ofSeconds(10)).atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(check::run);
        check.run();
    }

    protected PodDisruptionBudget checkPodDisruptionBudgetExists(ApicurioRegistry3 primary,
                                                                        String component) {
        final Cell<PodDisruptionBudget> rval = cell();
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() -> {
            PodDisruptionBudget pdb = client.policy().v1().podDisruptionBudget()
                    .withName(primary.getMetadata().getName() + "-" + component + "-poddisruptionbudget")
                    .get();
            assertThat(pdb).isNotNull();
            rval.set(pdb);
        });

        return rval.get();
    }

    protected NetworkPolicy checkNetworkPolicyExists(ApicurioRegistry3 primary, String component) {
        final Cell<NetworkPolicy> rval = cell();
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() -> {
            NetworkPolicy networkPolicy = client.network().v1().networkPolicies()
                    .withName(primary.getMetadata().getName() + "-" + component + "-networkpolicy").get();
            assertThat(networkPolicy).isNotNull();
            rval.set(networkPolicy);
        });

        return rval.get();
    }

    /**
     * Whether the given {@code StorageClass} (or the cluster's default, if {@code storageClassName}
     * is {@code null}) is backed by a CSI driver that advertises {@code fsGroupPolicy: File}.
     * <p>
     * {@code fsGroup} is only actually honored by the kubelet for CSI volumes whose driver opts into
     * it -- it is unconditionally skipped for {@code hostPath} and {@code local} volumes, which is
     * exactly what both of this project's usual test clusters default to (kind's bundled
     * {@code local-path-provisioner} and minikube's {@code storage-provisioner} addon are both
     * {@code hostPath}-backed). A test asserting PVC filesystem-permission behavior against either
     * would either silently pass for the wrong reason (both also happen to provision
     * world-writable directories) or fail for an environment limitation that has nothing to do with
     * the code under test. Callers should treat {@code false} as a reason to skip via
     * {@link org.junit.jupiter.api.Assumptions#assumeTrue(boolean, java.util.function.Supplier)},
     * not as a test failure.
     */
    protected boolean storageClassSupportsFsGroup(String storageClassName) {
        var storageClass = storageClassName != null
                ? client.storage().v1().storageClasses().withName(storageClassName).get()
                : client.storage().v1().storageClasses().list().getItems().stream()
                        .filter(sc -> "true".equals(sc.getMetadata().getAnnotations()
                                .get("storageclass.kubernetes.io/is-default-class")))
                        .findFirst().orElse(null);
        if (storageClass == null) {
            return false;
        }
        var driver = client.storage().v1().csiDrivers().withName(storageClass.getProvisioner()).get();
        if (driver == null) {
            // Not a CSI provisioner at all (e.g. local-path-provisioner's "rancher.io/local-path",
            // or minikube's "k8s.io/minikube-hostpath") -- no CSIDriver object exists to check, and
            // the volumes these produce are explicitly excluded from fsGroup handling.
            return false;
        }
        return "File".equals(driver.getSpec().getFsGroupPolicy());
    }

    private void configureRestAssured() {
        RestAssured.config = RestAssured.config()
                .httpClient(HttpClientConfig.httpClientConfig()
                        // Helps with port-forwarded connection issues.
                        .setParam(CONNECTION_TIMEOUT, 10 * 1000)
                        .setParam(SO_TIMEOUT, 5 * 1000)
                );
    }

    static KubernetesClient createK8sClient(String namespace) {
        return new KubernetesClientBuilder()
                .withConfig(new ConfigBuilder(Config.autoConfigure(null)).withNamespace(namespace).build())
                .build();
    }

    private List<HasMetadata> loadTestResources() throws IOException {
        var installFilePath = Path
                .of(getConfig().getValue(REMOTE_TESTS_INSTALL_FILE, String.class));
        try {
            var installFileRaw = Files.readString(installFilePath);
            // We're not editing the deserialized resources to replicate the user experience
            installFileRaw = installFileRaw.replace("PLACEHOLDER_NAMESPACE", namespace);
            return Serialization.unmarshal(installFileRaw);
        } catch (NoSuchFileException ex) {
            throw new OperatorException("Remote tests require an install file to be generated. " +
                    "Please run `make INSTALL_FILE=\"" + installFilePath + "\" dist-install-file` first, " +
                    "or see the README for more information.", ex);
        }
    }

    private void createTestResources() throws Exception {
        log.info("Creating generated resources into Namespace {}", namespace);
        loadTestResources().forEach(r -> {
            log.info("Creating resource kind {} with name {} in namespace {}", r.getKind(), r.getMetadata().getName(), namespace);
            if ("minikube".equals(deploymentTarget) && r instanceof Deployment d) {
                // See https://stackoverflow.com/a/46101923
                d.getSpec().getTemplate().getSpec().getContainers()
                        .forEach(c -> c.setImagePullPolicy("IfNotPresent"));
            }
            await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() -> {
                client.resource(r).inNamespace(namespace).createOrReplace();
                assertThat(client.resource(r).inNamespace(namespace).get()).isNotNull();
            });
        });
    }

    protected Deployment getOperatorDeployment() {
        List<Deployment> operatorDeployments = new ArrayList<>();
        await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() -> {
            operatorDeployments.clear();
            operatorDeployments.addAll(
                    client.apps().deployments()
                            .withLabels(Labels.getOperatorSelectorLabels())
                            .list().getItems()
            );
            assertThat(operatorDeployments).hasSize(1);
        });
        return operatorDeployments.get(0);
    }

    protected Pod waitOnOperatorPodReady() {
        Cell<Pod> pod = cell();
        // Wait until the operator pod name remains stable, we're occasionally having timeout when trying to access pod logs.
        // TODO: Handle pod restarts/redeployments.
        // TODO: Allow configuring wait time dilatation.
        await().atMost(MEDIUM_DURATION.multipliedBy(2)).during(ofSeconds(15)).ignoreExceptions().untilAsserted(() -> {
            var operatorPods = client.pods()
                    .withLabels(Labels.getOperatorSelectorLabels())
                    .list().getItems();
            assertThat(operatorPods)
                    .withFailMessage("Expected exactly one operator pod, but found: %s", operatorPods.stream().map(ResourceID::fromResource).toList())
                    .hasSize(1);
            if (pod.get() != null) {
                assertThat(ResourceID.fromResource(operatorPods.get(0)))
                        .withFailMessage("Operator pod changed: was %s, now %s", ResourceID.fromResource(pod.get()), ResourceID.fromResource(operatorPods.get(0)))
                        .isEqualTo(ResourceID.fromResource(pod.get()));
            }
            pod.set(operatorPods.get(0));
            assertThat(client.resource(pod.get()).isReady())
                    .withFailMessage("Operator pod %s is not ready. Conditions:\n%s", ResourceID.fromResource(pod.get()), toYAML(pod.get().getStatus().getConditions()))
                    .isTrue();
        });
        return pod.get();
    }

    private void cleanTestResources() throws Exception {
        if (cleanup) {
            log.info("Deleting generated resources from Namespace {}", namespace);
            loadTestResources().forEach(r -> {
                client.resource(r).inNamespace(namespace).delete();
            });
        }
    }

    private void createCRDs() {
        log.info("Creating CRDs");
        try {
            var crd = client.load(new FileInputStream(CRD_FILE));
            crd.createOrReplace();
            await().atMost(SHORT_DURATION).ignoreExceptions().untilAsserted(() -> {
                crd.resources().forEach(r -> assertThat(r.get()).isNotNull());
            });
        } catch (Exception e) {
            log.warn("Failed to create the CRD, retrying", e);
            createCRDs();
        }
    }

    private void startOperator() {
        app = CDI.current().select(App.class).get();
        app.start(configOverride -> {
            configOverride.withKubernetesClient(client);
            configOverride.withUseSSAToPatchPrimaryResource(false);
        });
    }

    private static final String STRIMZI_NAMESPACE = "strimzi-system";
    private static final AtomicBoolean STRIMZI_INSTALLED = new AtomicBoolean(false);

    // Installs the Strimzi operator once per JVM, cluster-wide: the operator Deployment lives
    // in a shared namespace and watches all namespaces, so each test class only needs the Kafka
    // CRs in its own namespace. Previously every test class downloaded and applied the full
    // Strimzi manifest — with a readiness wait per resource — into its own namespace, and the
    // operator pod had to boot per class. Test classes run strictly sequentially (see -T1 in
    // operator/Makefile), so a single shared install is safe.
    void applyStrimziResources() throws IOException {
        if (!STRIMZI_INSTALLED.compareAndSet(false, true)) {
            return;
        }
        try {
            installStrimzi();
        } catch (RuntimeException | Error | IOException e) {
            // Let the next class retry instead of cascading the failure into
            // broker-readiness timeouts in every remaining Kafka test class.
            STRIMZI_INSTALLED.set(false);
            throw e;
        }
    }

    private void installStrimzi() throws IOException {
        // Use Strimzi 0.47.0 which supports both KRaft mode and Kafka 3.9.x
        // Note: Strimzi 0.48+ removed support for Kafka 3.9.x, so we pin to 0.47.0
        var strimziClusterOperatorURL = new URL("https://github.com/strimzi/strimzi-kafka-operator/releases/download/0.47.0/strimzi-cluster-operator-0.47.0.yaml");
        try (BufferedInputStream in = new BufferedInputStream(strimziClusterOperatorURL.openStream())) {
            List<HasMetadata> resources = Serialization.unmarshal(in);
            createNamespace(client, STRIMZI_NAMESPACE);
            resources.forEach(r -> {
                if (r instanceof ClusterRoleBinding crb) {
                    crb.getSubjects().forEach(s -> s.setNamespace(STRIMZI_NAMESPACE));
                } else if (r instanceof RoleBinding rb) {
                    rb.getSubjects().forEach(s -> s.setNamespace(STRIMZI_NAMESPACE));
                } else if (r instanceof Deployment deployment) {
                    // Watch all namespaces, not just the one the operator is installed in
                    deployment.getSpec().getTemplate().getSpec().getContainers()
                            .forEach(c -> c.getEnv().stream()
                                    .filter(e -> "STRIMZI_NAMESPACE".equals(e.getName()))
                                    .forEach(e -> {
                                        e.setValue("*");
                                        e.setValueFrom(null);
                                    }));
                }
                log.info("Creating Strimzi resource kind {} in namespace {}", r.getKind(), STRIMZI_NAMESPACE);
                // Typed create for namespaced resources so the target namespace is unambiguous
                if (r instanceof Deployment deployment) {
                    client.apps().deployments().inNamespace(STRIMZI_NAMESPACE).resource(deployment)
                            .createOrReplace();
                } else if (r instanceof ServiceAccount sa) {
                    client.serviceAccounts().inNamespace(STRIMZI_NAMESPACE).resource(sa)
                            .createOrReplace();
                } else if (r instanceof ConfigMap cm) {
                    client.configMaps().inNamespace(STRIMZI_NAMESPACE).resource(cm).createOrReplace();
                } else if (r instanceof RoleBinding rb) {
                    client.rbac().roleBindings().inNamespace(STRIMZI_NAMESPACE).resource(rb)
                            .createOrReplace();
                } else {
                    // Cluster-scoped resources (ClusterRole, ClusterRoleBinding, CRDs)
                    client.resource(r).createOrReplace();
                }
            });
            // The stock manifest binds the operator's roles only via RoleBindings in the install
            // namespace; watching all namespaces (STRIMZI_NAMESPACE=*) needs them granted
            // cluster-wide (per Strimzi's "watch the whole cluster" docs). Leader election stays
            // namespaced on purpose.
            for (var clusterRole : List.of("strimzi-cluster-operator-namespaced",
                    "strimzi-cluster-operator-watched", "strimzi-entity-operator")) {
                client.rbac().clusterRoleBindings().resource(new ClusterRoleBindingBuilder()
                        .withNewMetadata().withName(clusterRole + "-clusterwide").endMetadata()
                        .withNewRoleRef("rbac.authorization.k8s.io", "ClusterRole", clusterRole)
                        .addNewSubject().withKind("ServiceAccount").withName("strimzi-cluster-operator")
                        .withNamespace(STRIMZI_NAMESPACE).endSubject()
                        .build()).createOrReplace();
            }
        }
        // Wait once for the shared operator to be running
        await().atMost(Duration.ofMinutes(2)).ignoreExceptions().untilAsserted(() -> {
            var deployment = client.apps().deployments().inNamespace(STRIMZI_NAMESPACE)
                    .withName("strimzi-cluster-operator").get();
            assertThat(deployment).as("strimzi-cluster-operator Deployment in %s", STRIMZI_NAMESPACE)
                    .isNotNull();
            assertThat(deployment.getStatus().getReadyReplicas()).isNotNull().isGreaterThanOrEqualTo(1);
        });
    }

    /**
     * Waits for a Kafka broker pod (deployed by Strimzi in KRaft mode) to become ready.
     * Pod naming follows the KafkaNodePool convention: {@code <cluster>-<nodepool>-<id>}.
     */
    void waitForKafkaBrokerReady(String clusterName) {
        await().atMost(KAFKA_BROKER_READY_TIMEOUT).ignoreExceptions().untilAsserted(() ->
                assertThat(client.pods().inNamespace(namespace).withName(clusterName + "-dual-role-0")
                        .get().getStatus().getConditions())
                        .filteredOn(c -> "Ready".equals(c.getType()))
                        .map(PodCondition::getStatus)
                        .containsOnly("True"));
    }

    /**
     * Waits for a KafkaSQL-backed registry deployment to have one ready replica and to log
     * the expected storage message.
     */
    void waitForKafkaSqlRegistryReady(ApicurioRegistry3 registry) {
        var deploymentName = registry.getMetadata().getName() + "-app-deployment";
        await().atMost(KAFKA_REGISTRY_READY_TIMEOUT).ignoreExceptions().untilAsserted(() -> {
            var readyReplicas = client.apps().deployments().inNamespace(namespace)
                    .withName(deploymentName).get().getStatus().getReadyReplicas();
            assertThat(readyReplicas).isNotNull().isEqualTo(1);
            var podName = client.pods().inNamespace(namespace).list().getItems().stream()
                    .map(pod -> pod.getMetadata().getName())
                    .filter(name -> name.startsWith(deploymentName))
                    .findFirst().get();
            assertThat(client.pods().inNamespace(namespace).withName(podName).getLog())
                    .contains("Using Kafka-SQL artifactStore");
        });
    }

    static void createNamespace(KubernetesClient client, String namespace) {
        log.info("Creating Namespace {}", namespace);
        client.resource(
                        new NamespaceBuilder().withNewMetadata().addToLabels("app", "apicurio-registry-operator-test")
                                .withName(namespace).endMetadata().build())
                .createOrReplace();
    }

    static String calculateNamespace() {
        return "test-" + UUID.randomUUID().toString().substring(0, 7);
    }

    static void setDefaultAwaitilityTimings() {
        Awaitility.setDefaultPollInterval(POLL_INTERVAL_DURATION);
        Awaitility.setDefaultTimeout(LONG_DURATION);
    }

    void createResources(List<HasMetadata> resources, String resourceType) {
        resources.forEach(r -> {
            log.info("Creating {} resource kind {} in namespace {}", resourceType, r.getKind(), namespace);
            // createOrReplace is synchronous: it throws on failure and the resource exists when
            // it returns. A read-back poll here used to cost ~3 s per resource on a loaded CI
            // runner (per class, per test group). CRD establishment is awaited explicitly at
            // the call sites that create CRs right after.
            client.resource(r).inNamespace(namespace).createOrReplace();
        });
    }

    @AfterEach
    void afterEach() {
        if (cleanup) {
            log.info("Deleting CRs");
            client.resources(ApicurioRegistry3.class).list().getItems()
                    .forEach(cr -> k8sCell(client, () -> cr).delete(MEDIUM_DURATION, SHORT_DURATION));
            await().atMost(MEDIUM_DURATION).untilAsserted(() -> {
                var registryDeployments = client.apps().deployments().inNamespace(namespace)
                        .withLabels(getOperatorManagedLabels()).list().getItems();
                assertThat(registryDeployments.size()).isZero();
            });
        }
    }

    @AfterAll
    void afterAll() throws Exception {
        portForwardManager.close();
        if (operatorDeployment == OperatorDeployment.local) {
            app.stop();
            log.info("Creating new K8s Client");
            // create a new client bc operator has closed the old one
            client = createK8sClient(namespace);
        } else {
            cleanTestResources();
        }
        podLogManager.stopAndWait();
        if (cleanup) {
            log.info("Deleting namespace : {}", namespace);
            assertThat(client.namespaces().withName(namespace).delete()).isNotNull();
            // Namespace deletion is asynchronous: the API server only removes the namespace
            // object once every resource inside it — including cluster-wide-scoped ones like
            // Ingress hostnames — has actually been garbage-collected. The delete call above
            // only confirms the request was accepted, not that cleanup finished. Without
            // waiting here, the next test class to run (e.g. the Keycloak-based auth tests,
            // which all reuse the same Ingress hostname) can start before this namespace's
            // Ingress is actually gone, and get rejected by the ingress admission webhook for
            // a "host already defined" conflict that has nothing to do with its own test.
            await().atMost(MEDIUM_DURATION).untilAsserted(() -> {
                assertThat(client.namespaces().withName(namespace).get()).isNull();
            });
            log.info("Namespace {} fully terminated", namespace);
        }
        client.close();
    }
}
