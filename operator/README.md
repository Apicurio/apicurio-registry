# Apicurio Registry Operator

This Apicurio Registry subproject makes use of `make` to execute common tasks. To show an overview of the available
commands, run `make help`. To show the current configuration, run `make config-show`. Configuration is passed either as
an environment variable, or with the command, e.g. `make SKIP_TESTS=true build`. This README assumes you are in the same directory, unless stated otherwise.

## Prerequisites

### Build

| Tool            | Version |
|-----------------|---------|
| JDK             | 17      |
| Maven           | TODO    |
| Docker / Podman | TODO    |

### Test and Deploy

| Platform   | Version |
|------------|---------|
| Kubernetes | 1.25+   |
| OpenShift  | 4.12+   |

## Quickstart

### Published Version Quickstart

You can install a published version of the Apicurio Registry Operator from the OperatorHub, or Operator Marketplace (on
OpenShift). Alternatively, you can use the following steps:

1. Log in to your Kubernetes or OpenShift cluster with `kubectl` or `oc`.
2. Choose a namespace where the operator will be deployed:
   ```shell
   export NAMESPACE=apicurio-registry
   ```
3. Choose a released version, e.g.:
   ```shell
   export VERSION=3.2.6
   ```
   See the [releases page](https://github.com/Apicurio/apicurio-registry/releases) for available versions. You can also use `main` to install the latest development version.
4. Run:
   ```shell
   curl -sSL "https://raw.githubusercontent.com/Apicurio/apicurio-registry/$VERSION/operator/install/install.yaml" | sed "s/PLACEHOLDER_NAMESPACE/$NAMESPACE/g" | kubectl -n $NAMESPACE apply -f -
   kubectl -n $NAMESPACE apply -f controller/src/main/deploy/examples/simple.apicurioregistry3.yaml
   ```

### Local Development Quickstart

For the fastest iteration during development, you can run the operator on your local machine, against a local or remote cluster.

The following steps have been tested for OpenShift:

1. Log in to your OpenShift cluster with `kubectl` or `oc`.
2. Choose a namespace where the operator will be deployed:
   ```shell
   export NAMESPACE=apicurio-registry
   ```
3. Build the operator:
   ```shell
   make SKIP_TESTS=true build
   ```
   *NOTE: This step only has to be repeated when the API model changes.*

4. Run:
   ```shell
   make dev
   ```
   This will run the operator in Quarkus development mode with live reload.

5. Apply an example Apicurio Registry CR:
   ```shell
   kubectl apply -f controller/src/main/deploy/examples/simple.apicurioregistry3.yaml
   ```

### On-cluster Development Quickstart

1. Create an image repository for your operator build, e.g. `quay.io/foo/apicurio-registry-3-operator`:
    ```shell
   export IMAGE_REGISTRY=quay.io/foo
    ```
2. Log in to your Kubernetes or OpenShift cluster with `kubectl` or `oc`.
3. Create a namespace where the operator will be deployed:
    ```shell
   export NAMESPACE=apicurio-registry
    ```
4. Run:
    ```shell
   make SKIP_TESTS=true quickstart
    ```
5. Deploy Apicurio Registry:
    ```shell
   kubectl apply -f controller/src/main/deploy/examples/simple.apicurioregistry3.yaml
    ```

After you're done, run `make undeploy`.

### Step-by-Step On-cluster Development Quickstart

To build the operator executable, run:

```shell
make build
```

Available options:

| Option     | Type             | Default value | Description               |
|------------|------------------|---------------|---------------------------|
| SKIP_TESTS | `true` / `false` | `false`       | -                         |
| BUILD_OPTS | string           | -             | Additional Maven options. |

*NOTE: The operator is part of Apicurio Registry within a single multi-module Maven project. You can skip this step if you
have built the entire project already.*

then, to build the operator image, run:

```shell
make image-build
```

Available options:

| Option               | Type   | Default value                  | Description                           |
|----------------------|--------|--------------------------------|---------------------------------------|
| IMAGE_REGISTRY       | string | `quay.io/apicurio`             | -                                     |
| IMAGE_NAME           | string | `apicurio-registry-3-operator`   | -                                     |
| IMAGE_TAG            | string | *(current version, lowercase)* | -                                     |
| ADDITIONAL_IMAGE_TAG | string | -                              | Tag the image with an additional tag. |

After the image is built, push it by running:

```shell
make image-push
```

*Options are the same as `image-build`.*

You can now deploy the operator to your current cluster (as configured by `kubectl`):

```shell
make deploy
```

Available options:

| Option             | Type   | Default value                                           | Description                                       |
|--------------------|--------|---------------------------------------------------------|---------------------------------------------------|
| NAMESPACE          | string | `default`                                               | Namespace to which the operator will be deployed. |
| REGISTRY_APP_IMAGE | string | `quay.io/apicurio/apicurio-registry:latest-snapshot`    | -                                                 |
| REGISTRY_UI_IMAGE  | string | `quay.io/apicurio/apicurio-registry-ui:latest-snapshot` | -                                                 |

To remove the operator from your cluster, run:

```shell
make undeploy
```

Available options:

| Option    | Type   | Default value | Description                                       |
|-----------|--------|---------------|---------------------------------------------------|
| NAMESPACE | string | `default`     | Namespace to which the operator will be deployed. |

## Testing

*NOTE: This section is specific to the `operator/controller` and `operator/olm-tests` modules, since the tests in the `operator/model` are very simple.*

There are 3 ways to run the operator tests:

- `local` runs the operator on the developer machine (**the default**).
- `remote` runs the operator in a cluster (requires additional prerequisites, see below).
- `olm` runs the OLM tests with the operator deployed in a cluster (these are located in a separate Maven module `operator/olm-tests`).

The Maven property `-DskipOperatorTests=false` is used to explicitly enable the testing of the operator modules, since they require a cluster to run against.

### Local Tests

1. Create a Minikube cluster, unless you already have a cluster available:
    ```shell
   minikube start
    ```

2. To enable testing of Ingresses on Minikube, run (in a separate terminal):
   ```shell
   minikube addons enable ingress
   minikube tunnel
   ```

3. Run:
   ```shell
   mvn clean verify -pl controller -am -DskipOperatorTests=false
   ```
   or
   ```shell
   make build
   ```

Available configuration options:

| Option                        | Type               | Default value | Description                                                                                                                                             |
|-------------------------------|--------------------|---------------|---------------------------------------------------------------------------------------------------------------------------------------------------------|
| test.operator.deployment-type | `local` / `remote` | `local`       | Specifies the way that the operator is deployed for testing.                                                                                            |
| test.operator.ingress-skip    | `true` / `false`   | `false`       | Skip testing of Ingresses. Useful when testing on clusters without an Ingress controller or without an accessible base hostname.                        |
| test.operator.ingress-host    | string             | -             | Used when testing Ingresses. For some clusters, you might need to provide the base hostname from where the applications on your cluster are accessible. |
| test.operator.cleanup-enabled | `true` / `false`   | `true`        | Clean test namespaces from the cluster after the tests finish.                                                                                          |
| test.operator.gitops.pv.storage-class | string      | -             | StorageClass for `GitOpsPersistentVolumeITTest`'s PVC-backed GitOps volume. Needs a CSI driver advertising `fsGroupPolicy: File` to actually exercise the permission fix; unset uses the cluster's default storage class, which works against most managed Kubernetes offerings but not against kind/minikube's default `hostPath`-backed one (the test skips with a clear reason in that case; see the CI workflow for how it installs a CSI driver fixture). |

### Remote Tests

1. Create a Minikube cluster, unless you already have a cluster available:
    ```shell
   minikube start
    ```

2. To enable testing of Ingresses on Minikube, run (in a separate terminal):
   ```shell
   minikube addons enable ingress
   minikube tunnel
   ```

3. Build and push the operator image:
   ```shell
   make SKIP_TESTS=true build image-build image-push
   ```

4. Generate operator test install file:
   ```shell
   make INSTALL_FILE=controller/target/test-install.yaml dist-install-file
   ```
   alternatively, if you want to enable remote debugging:
   ```shell
   make INSTALL_FILE=controller/target/test-install.yaml DEBUG=true dist-install-file
   ```

5. Run:
   ```shell
   mvn verify -pl controller -am -DskipOperatorTests=false -Dtest.operator.deployment-type=remote
   ```

*NOTE: Running `mvn clean` will delete controller/target/test-install.yaml, so it has to be run before step 3, if needed.*

Configuration options for the remote tests are same as those for the local tests, but the following options are additionally available:

| Option                             | Type                      | Default value                                                 | Description                                                                                                                                                                                                                                                                       |
|------------------------------------|---------------------------|---------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| test.operator.deployment-target    | `kubernetes` / `minikube` | `kubernetes`                                                  | Modify the deployment for the given cluster type. *NOTE: This should only be necessary for minikube with a shared docker daemon, but the OLM tests still require the bundle and catalog images to be pushed to a remote registry. Please report to us if you find out otherwise.* |
| test.operator.install-file         | string                    | `${projectRoot}/operator/controller/target/test-install.yaml` | The install file that is used to deploy the operator for testing, must be generated before testing. *NOTE: More information about the install file are below in the __Distribution and Release__ section.*                                                                        |
| test.operator.remote-debug-enabled | boolean                   | `false`                                                       | Whether to enable remote debugging for the operator. Debugger can be attached to the local port `15005`. Test install file **must** have been generated with debugging support.                                                                                                   |

### Remote Tests with OLM Tests

OLM tests are similar to the remote tests in that the operator is deployed into the target cluster. However, they are located in a separate Maven module `operator/olm-tests`, and require the bundle and catalog images to have been built. You can control whether they are executed by using Maven options `-pl` and `-am`. The following steps will run both the remote tests and the OLM tests:

1. Create a Minikube cluster, unless you already have a cluster available:
    ```shell
   minikube start
    ```

2. To enable testing of Ingresses and OLM on Minikube, run (in a separate terminal):
   ```shell
   minikube addons enable ingress
   minikube addons enable olm
   minikube tunnel
   ```

3. Build and push the operator image, bundle image, and catalog image:
   ```shell
   make SKIP_TESTS=true build image-build image-push bundle catalog
   ```

4. Run:
   ```shell
   make INSTALL_FILE=controller/target/test-install.yaml dist-install-file
   mvn verify -DskipOperatorTests=false -Dtest.operator.deployment-type=remote -Dtest.operator.catalog-image=$(make VAR=CATALOG_IMAGE variable-get)
   ```
   or
   ```shell
   make test-remote-all
   ```
   for convenience.

*NOTE: Use `-pl olm-tests -am` or `BUILD_OPTS="-pl olm-tests -am"` to only run the OLM tests.*

Configuration options for the remote + OLM tests are same as those for the remote tests, but the following options are additionally available:

| Option                      | Type       | Default value | Description                                                                                   |
|-----------------------------|------------|---------------|-----------------------------------------------------------------------------------------------|
| test.operator.catalog-image | string     | -             | Catalog image that is used to deploy the operator for testing with OLM.                       |
| test.operator.olm-version   | `0` or `1` | `0`           | Use OLM v0 resources or OLM v1 resources to deploy the "subscription" (or cluster extension). |

#### How To: Debug a remote test in Intellij Idea

This quick guide will show you how to debug a single test in remote mode in Idea:

1. (Optional) Build and push your operator image using the steps described earlier.
2. Generate the test install file (also described above).
   - If you want to use the snapshot operator image from upstream, pass `IMAGE_TAG=latest-snapshot` when generating the test install file.
3. Run the test from the editor - click on the green "run" symbol, and then e.g. `Debug 'smoke()'`.
4. Wait until the debug panel shows up, and then stop the test.
5. Pin the test tab, so it is not removed.
6. Open the run configuration by clicking on `⋮` and then `Modify run configuration...`.
7. Enter the following after the `-ea`: `-Dtest.operator.deployment-type=remote -Dtest.operator.ingress-host=apps.cluster.example`.
   - Modify the ingress host to point to your cluster.
8. Re-run the test.

## Distribution and Release

### Install File

You can create an installation file with the resources required to run the operator as follows:

```shell
make dist-install-file
```

There are two install variants:

- **`install.yaml`** (`make dist-install-file`) - all-namespaces install with cluster-wide RBAC. The operator watches every namespace. This is the default.
- **`install-namespaced.yaml`** (`make dist-install-file-namespaced`) - single-namespace, least-privilege install. Namespace-scoped RBAC (plus a small ClusterRole for CR discovery), and the operator only watches the namespace it is deployed into. Like `install.yaml`, it has `PLACEHOLDER_NAMESPACE` baked into the manifests, so substitute your target namespace before applying (a plain `kubectl -n` does not override the `metadata.namespace` already set in the file), e.g. `sed "s/PLACEHOLDER_NAMESPACE/my-namespace/g" install-namespaced.yaml | kubectl -n my-namespace apply -f -`. If the target namespace previously ran `install.yaml`, see [RBAC](#rbac) for the cluster-scoped objects you need to delete afterwards.

`make dist` produces both.

Available options:

| Option                  | Type   | Default value                                                              | Description |
|-------------------------|--------|---------------------------------------------------------------------------|-------------|
| INSTALL_FILE            | string | `install/apicurio-registry-operator-`*(current version)*`.yaml`           | Output path for the all-namespaces install file. |
| INSTALL_NAMESPACED_FILE | string | `install/apicurio-registry-operator-namespaced-`*(current version)*`.yaml` | Output path for the single-namespace install file. |
| INSTALL_NAMESPACE  | string | `PLACEHOLDER_NAMESPACE`                                         | -           |
| IMAGE_REGISTRY     | string | `quay.io/apicurio`                                              | -           |
| IMAGE_NAME         | string | `apicurio-registry-3-operator`                                    | -           |
| IMAGE_TAG          | string | *(current version, lowercase)*                                  | -           |
| REGISTRY_APP_IMAGE | string | `quay.io/apicurio/apicurio-registry:latest-snapshot`            | -           |
| REGISTRY_UI_IMAGE  | string | `quay.io/apicurio/apicurio-registry-ui:latest-snapshot`         | -           |

*NOTE: The CRD file must have been generated using `make build`.*

### Distribution Archive

You can also create a `tar.gz` archive that contains the installation file, installation instructions, examples, license
information, and other by running:

```shell
make dist
```

Available options:

| Option             | Type   | Default value                                           | Description |
|--------------------|--------|---------------------------------------------------------|-------------|
| IMAGE_REGISTRY     | string | `quay.io/apicurio`                                      | -           |
| IMAGE_NAME         | string | `apicurio-registry-3-operator`                            | -           |
| IMAGE_TAG          | string | *(current version, lowercase)*                          | -           |
| REGISTRY_APP_IMAGE | string | `quay.io/apicurio/apicurio-registry:latest-snapshot`    | -           |
| REGISTRY_UI_IMAGE  | string | `quay.io/apicurio/apicurio-registry-ui:latest-snapshot` | -           |

*NOTE: The CRD file and licenses must have been generated using `make build`.*

## OLM

### Operator Bundle

You can create OLM bundle files by running:

```shell
make bundle-build
```

Available options:

| Option                   | Type   | Default value                           | Description                                                                                          |
|--------------------------|--------|-----------------------------------------|------------------------------------------------------------------------------------------------------|
| CHANNEL                  | string | *(auto-derived, e.g. `3.3.x`)*         | Minor-version channel, derived from the project version.                                             |
| ROLLING_CHANNEL          | string | *(empty)*                               | Set to `3.x` to include the rolling channel. CI sets this for main-branch releases.                  |
| CHANNELS                 | string | `ROLLING_CHANNEL,CHANNEL` or `CHANNEL`  | Computed from `ROLLING_CHANNEL` and `CHANNEL`. Do not override directly.                             |
| DEFAULT_CHANNEL          | string | `ROLLING_CHANNEL` or `CHANNEL`          | Default channel for new installations.                                                               |
| PREVIOUS_PACKAGE_VERSION | string | *(set in Makefile)*                     | Last released version; determines the `replaces` field.                                              |

*NOTE: The CRD file must have been generated using `make build`.*

See [RELEASING.md](RELEASING.md) for details on how channels work across main and maintenance branches.

Then, to create a bundle image, run:

```shell
make bundle-image-build
```

Available options:

| Option                | Type   | Default value                            | Description                           |
|-----------------------|--------|------------------------------------------|---------------------------------------|
| IMAGE_REGISTRY        | string | `quay.io/apicurio`                       | -                                     |
| BUNDLE_IMAGE_NAME     | string | `apicurio-registry-3-operator-bundle`    | -                                     |
| BUNDLE_IMAGE_TAG      | string | *(current version, lowercase)*           | -                                     |
| ADDITIONAL_BUNDLE_TAG | string | -                                        | Tag the image with an additional tag. |

After the bundle image is built, push it by running:

```shell
make bundle-image-push
```

*Options are the same as `bundle-image-build`.*

### Operator Catalog

After you have built and pushed the bundle image, you can build a catalog to use with OLM:

*NOTE: We do not currently release our own upstream catalog image, we only build one for testing.*

```shell
make catalog-build
```

Then, to create a catalog image, run:

```shell
make catalog-image-build
```

Available options:

| Option                 | Type   | Default value                                                       | Description                           |
|------------------------|--------|---------------------------------------------------------------------|---------------------------------------|
| IMAGE_REGISTRY         | string | `quay.io/apicurio`                                                  | -                                     |
| CATALOG_IMAGE_NAME     | string | `apicurio-registry-3-operator-catalog`                              | -                                     |
| CATALOG_IMAGE_TAG      | string | *(current version, lowercase)*                                      | -                                     |
| ADDITIONAL_CATALOG_TAG | string | `latest` *(with version suffix, lowercase, e.g. `latest-snapshot`)* | Tag the image with an additional tag. |

After the catalog image is built, push it by running:

```shell
make catalog-image-push
```

*Options are the same as `catalog-image-build`.*

### OLM On-cluster Quickstart

After you have built and pushed the bundle and catalog images, to deploy the operator to the cluster using OLM, run:

```shell
make catalog-deploy # Use CATALOG_NAMESPACE=openshift-marketplace for OpenShift.
make catalog-subscription-deploy # Same here.
```

Available options:

| Option            | Type       | Default value | Description                                                                                                                       |
|-------------------|------------|---------------|-----------------------------------------------------------------------------------------------------------------------------------|
| OLM_VERSION       | `0` or `1` | `0`           | Use OLM v0 resources or OLM v1 resources to deploy the "subscription" (or cluster extension).                                     |
| NAMESPACE         | string     | `default`     | Namespace to which the operator will be deployed.                                                                                 |
| CATALOG_NAMESPACE | string     | `olm`         | Namespace to which the catalog will be deployed. Usually `olm` for Minikube/Kubernetes and `openshift-marketplace` for OpenShift. |

## Notes

### Watched Namespaces

Namespace that are watched by the operator are configured using `APICURIO_OPERATOR_WATCHED_NAMESPACES` environment variable. Its value is configured to reflect the OLM annotation `olm.targetNamespaces` by default. This means that if the operator is installed with the default install file (`install.yaml`) and not by OLM, the annotation is empty, which means the operator will watch **all namespaces**. Because of this, cluster-level RBAC resources are used by that install file.

For a single-namespace, least-privilege deployment there is a second install file, `install-namespaced.yaml`. It uses namespace-scoped RBAC and pins `APICURIO_OPERATOR_WATCHED_NAMESPACES` to the operator's own namespace, so the operator only watches and reconciles resources in the namespace it is deployed into. See the [Install File](#install-file) section.

### RBAC

The RBAC consumed by the OLM bundle is split by scope so that single-namespace installs stay least-privilege:

- `controller/src/main/deploy/rbac/namespaced/cluster-role.yaml` holds only cluster-scoped rules (watching `apicurioregistries3` CRs cluster-wide plus reading the CRD). It becomes `clusterPermissions` in the CSV.
- `controller/src/main/deploy/rbac/namespaced/role.yaml` holds workload rules (deployments, services, secrets, and mutating access to the CR it reconciles). It becomes `permissions` in the CSV.

How OLM materializes `permissions` depends on the OperatorGroup's install mode, not on the CSV. For SingleNamespace/OwnNamespace/MultiNamespace, OLM creates a Role + RoleBinding in the target namespace(s), so the workload verbs stay namespace-scoped. For AllNamespaces (target `*`), OLM promotes each `permissions` rule to a ClusterRole + ClusterRoleBinding, so those verbs (including `patch`/`update` on the CR) become cluster-wide. In other words the least-privilege / namespace-scoped guarantee applies to single-namespace installs; AllNamespaces is intentionally cluster-wide (as it was before this split). The read-only CR discovery verbs in `cluster-role.yaml` stay cluster-scoped and least-privilege in every mode.

For non-OLM (manifest) installs there are two variants:

- `install.yaml` uses the all-namespaces RBAC in `controller/src/main/deploy/rbac/cluster` (a single ClusterRole with all rules). Built from `controller/src/main/deploy/install/default`.
- `install-namespaced.yaml` uses `rbac/namespaced` (the same split as the OLM bundle) and watches only its own namespace. Built from `controller/src/main/deploy/install/namespaced`.

Both variants can live on the same cluster, and `install-namespaced.yaml` can be applied more than once for different namespaces. That works because the namespaced variant suffixes its cluster-scoped RBAC object names with the install namespace, so every install owns its own ClusterRole and ClusterRoleBinding. Without the suffix, `kubectl apply` would replace the other install's objects outright (`rules` and `subjects` are atomic lists, not merged), leaving the other operator without the permissions it needs. The suffix is applied by a patch in `install/namespaced/kustomization.yaml` rather than in `rbac/namespaced`, because `rbac/namespaced` is also consumed by the CSV overlay, where OLM owns cluster-scoped naming. `NamespacedInstallFileTest` fails if the names ever collide again. The CRD is shared by both files on purpose and is not suffixed.

**Replacing an all-namespaces install with the namespaced one needs a manual cleanup step.** Both variants use the same ServiceAccount name (`apicurio-registry-operator`) and the same Deployment name, so applying `install-namespaced.yaml` into a namespace that already runs `install.yaml` replaces the Deployment in place and adds the suffixed ClusterRole and ClusterRoleBinding, but it does not touch the previous unsuffixed `apicurio-registry-operator-clusterrolebinding`, which still names that same ServiceAccount. RBAC grants are additive, so the operator keeps its cluster-wide verbs and `kubectl apply` still reports success: the privileges are not actually dropped. Remove the leftover pair explicitly:

```shell
kubectl delete clusterrolebinding apicurio-registry-operator-clusterrolebinding
kubectl delete clusterrole apicurio-registry-operator-clusterrole
```

Both of those objects are shared by every all-namespaces install on the cluster, so only delete them once no `install.yaml` deployment is left. This does not affect a fresh namespaced install on a cluster that never ran `install.yaml`.

**Keep permissions in sync manually.** These rules are duplicated transitively in `olm-tests/src/test/deploy/olmv1/cluster-role.yaml` (the installer ClusterRole used by the OLM v1 tests). There is no generation step that rewrites one from the other, so any change to the operator's permissions must be applied in both places, and the RBAC files carry a comment reminding of this. Two unit tests guard against mistakes: `RbacInstallerSyncTest` fails if the installer ClusterRole is not a superset of the operator's runtime permissions, and `RbacSplitTest` fails if the cluster/namespace tier split is broken (for example a workload rule added to `cluster-role.yaml`, which OLM would then grant cluster-wide in every install mode).

### Leader Election

The operator supports Kubernetes leader election to enable high availability (HA) deployments.
When leader election is enabled, multiple operator replicas can run simultaneously, with only one active leader performing reconciliation. If the leader pod fails, another replica automatically takes over.

Leader election uses the `coordination.k8s.io/v1` Lease API, which is the standard Kubernetes mechanism for leader election ([Kubernetes Lease documentation](https://kubernetes.io/docs/concepts/architecture/leases/#leader-election)).

The following environment variables control leader election:

| Environment Variable                                 | Description                                              | Default Value                          |
|------------------------------------------------------|----------------------------------------------------------|----------------------------------------|
| `APICURIO_OPERATOR_LEADER_ELECTION_ENABLED`          | Enable or disable leader election.                       | `true`                                |
| `APICURIO_OPERATOR_LEADER_ELECTION_LEASE_NAME`       | Name of the Lease resource used for leader election.     | `apicurio-registry-operator-lease`     |
| `APICURIO_OPERATOR_LEADER_ELECTION_LEASE_NAMESPACE`  | Namespace of the Lease resource. Falls back to `POD_NAMESPACE`. | *(value of `POD_NAMESPACE`)*    |

To disable leader election, set the `APICURIO_OPERATOR_LEADER_ELECTION_ENABLED` environment variable to `false` on the operator Deployment:

```yaml
env:
  - name: APICURIO_OPERATOR_LEADER_ELECTION_ENABLED
    value: "false"
```

**RBAC**: The operator's ClusterRole already includes the required permissions for `coordination.k8s.io` leases (`get`, `create`, `update`). No additional RBAC configuration is needed.

### HTTP Compression

Apicurio Registry compresses REST API responses by default at the application level, with a JAX-RS interceptor that applies `quarkus.http.compress-media-types` when the client sends `Accept-Encoding: gzip`, and decompresses gzip request bodies (`quarkus.http.enable-decompression=true`). Vert.x-level response compression (`quarkus.http.enable-compression`) is off: it intermittently lost responses (issues #10855 and #10992).

**Note for Operator Deployments:** If your deployment is fronted by an Ingress controller, reverse proxy (e.g., Nginx), or CDN that also performs gzip compression, you may experience double-compression or unnecessary CPU overhead. `quarkus.http.enable-compression`, `quarkus.http.enable-decompression`, and `quarkus.http.compress-media-types` are all `BUILD_AND_RUN_TIME_FIXED` properties in Quarkus — they can be set via environment variable at build time, but once the Registry image is built, that value is baked in and setting the environment variable on a running Pod (via `env:` in the CR) has no effect. In such cases, you should configure your Ingress or proxy to pass through the compressed responses or handle decompression at the edge appropriately.

**Runtime Kill Switch:** To disable application-level **response** compression at runtime without rebuilding the image, set `APICURIO_REST_COMPRESSION_ENABLED=false` in your CR's `env:` block. This disables the custom JAX-RS response compression interceptor, so REST API responses will be returned uncompressed. Note that Vert.x-level request decompression (`quarkus.http.enable-decompression`) is a build-time-fixed property and remains active independently of this setting — clients can still send gzip-compressed request bodies.

**Decompression Limits:** Compressed request bodies that exceed `quarkus.http.limits.max-body-size` (50 MB) after decompression are rejected with HTTP `400` or `413`, preventing decompression-bomb attacks.
