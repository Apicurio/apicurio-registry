package io.apicurio.registry.operator;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

public class Configuration {

    private static final Logger log = LoggerFactory.getLogger(Configuration.class);

    private static final Config config = ConfigProvider.getConfig();

    private Configuration() {
    }

    public static String getAppImage() {
        return config.getOptionalValue("registry.app.image", String.class)
                .or(() -> config.getOptionalValue("related.image.registry.app.image", String.class))
                .orElseThrow(() -> new OperatorException("Required configuration option 'registry.app.image' is not set."));
    }

    public static String getUIImage() {
        return config.getOptionalValue("registry.ui.image", String.class)
                .or(() -> config.getOptionalValue("related.image.registry.ui.image", String.class))
                .orElseThrow(() -> new OperatorException("Required configuration option 'registry.ui.image' is not set."));
    }

    public static Optional<String> getConsolePluginImage() {
        return config.getOptionalValue("registry.console-plugin.image", String.class)
                .or(() -> config.getOptionalValue("related.image.registry.console-plugin.image", String.class));
    }

    public static String getGitOpsSyncImage() {
        return config.getOptionalValue("registry.gitops-sync.image", String.class)
                .or(() -> config.getOptionalValue("related.image.registry.gitops-sync.image", String.class))
                .orElseThrow(() -> new OperatorException("Required configuration option 'registry.gitops-sync.image' is not set."));
    }

    public static String getRegistryVersion() {
        return config.getOptionalValue("registry.version", String.class)
                .orElseThrow(() -> new OperatorException("Required configuration option 'registry.version' is not set."));
    }

    public static String getDefaultBaseHost() {
        return config.getOptionalValue("apicurio.operator.default-base-host", String.class)
                .map(v -> "." + v)
                .orElse("");
    }

    public static boolean isLeaderElectionEnabled() {
        if (getLeaderElectionLeaseNamespace().isEmpty()) {
            return false;
        }
        return config.getOptionalValue("apicurio.operator.leader-election.enabled", Boolean.class)
                .orElse(true);
    }

    public static String getLeaderElectionLeaseName() {
        return config.getOptionalValue("apicurio.operator.leader-election.lease-name", String.class)
                .orElse("apicurio-registry-operator-lease");
    }

    public static Optional<String> getLeaderElectionLeaseNamespace() {
        return config.getOptionalValue("apicurio.operator.leader-election.lease-namespace", String.class)
                .filter(namespace -> !namespace.isBlank())
                .or(Configuration::getControllerNamespace);
    }

    public static Optional<String> getControllerNamespace() {
        return Optional.ofNullable(System.getenv("POD_NAMESPACE"))
                .filter(namespace -> !namespace.isBlank());
    }

    /**
     * Whether cluster-scoped OpenShift ConsolePlugin management is explicitly enabled by the cluster
     * administrator. Defaults to {@code false} so tenant CRs cannot mint cluster-wide console plugins
     * unless an administrator opts in.
     */
    public static boolean isConsolePluginEnabled() {
        return config.getOptionalValue("apicurio.operator.console-plugin.enabled", Boolean.class)
                .orElse(false);
    }

    /**
     * Namespaces from which {@code ApicurioRegistry3} CRs are permitted to manage the cluster-scoped
     * OpenShift {@code ConsolePlugin}. Defaults to the operator's own namespace ({@code POD_NAMESPACE})
     * when {@code apicurio.operator.console-plugin.allowed-namespaces} is not configured. Wildcards
     * ({@code *}) are rejected.
     */
    public static Set<String> getConsolePluginAllowedNamespaces() {
        var configured = config.getOptionalValue("apicurio.operator.console-plugin.allowed-namespaces", String.class)
                .filter(value -> !value.isBlank());
        if (configured.isPresent()) {
            var rawEntries = Arrays.stream(configured.get().split(","))
                    .map(String::trim)
                    .filter(ns -> !ns.isEmpty())
                    .toList();
            if (rawEntries.contains("*")) {
                log.warn("Ignoring wildcard '*' in 'apicurio.operator.console-plugin.allowed-namespaces'; "
                        + "explicit admin-controlled namespace names must be listed.");
            }
            return rawEntries.stream()
                    .filter(ns -> !"*".equals(ns))
                    .collect(Collectors.toUnmodifiableSet());
        }
        return getControllerNamespace().map(Set::of).orElse(Set.of());
    }
}
