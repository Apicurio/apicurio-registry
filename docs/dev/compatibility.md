# Compatibility and Breaking-Change Guide for Developers

This guide is for Apicurio Registry **developers and reviewers**. It describes the
areas of the codebase where changes can break users, what the repository currently
does to manage those risks, and proposed policies where no mechanism exists yet.

> **Scope:** This is a developer-facing guide. End-user upgrade, migration, and
> rollback instructions are maintained in the user documentation:
> `docs/modules/ROOT/pages/getting-started/assembly-versioning-support-policy.adoc`,
> the per-version upgrade pages such as `assembly-upgrading-to-3-4.adoc`, and
> `assembly-migrating-registry-v2-v3.adoc`.

> **Policy status:** Sections labeled **Current behavior** are verified from the
> current codebase. Sections labeled **Proposed policy** are recommended rules
> derived from that behavior; they are **not enforced automatically** unless the
> section says so.

---

## 1. REST API compatibility

### Current behavior

- The canonical v3 API contract is the OpenAPI document at
  `common/src/main/resources/META-INF/openapi.json`.
- Java v3 resource interfaces are generated from this spec by the
  `apicurio-codegen-maven-plugin` (see `common/pom.xml`).
- Implementations live in `app/src/main/java/io/apicurio/registry/rest/v3/impl/`.
- Client SDKs (`go-sdk/`, `python-sdk/`, `typescript-sdk/`, `java-sdk/`) are
  regenerated from the same OpenAPI spec, usually via Kiota.
- The `.github/workflows/validate-openapi.yaml` CI job lints the spec with
  Spectral when it changes.
- The `.claude/skills/sdk-update/SKILL.md` SDK update skill explicitly reminds
  authors to check backward compatibility.

Because the spec is the source of truth, any change to it is propagated to the
Java interfaces, the SDKs, and the UI. There is no separate compatibility shim.

### Proposed policy

Treat `common/src/main/resources/META-INF/openapi.json` as a public contract.

- **Patch/minor releases:** only additive changes. New request/response fields
  must be optional. New endpoints, query parameters, and optional enum values are
  allowed.
- **Breaking changes** (removing or renaming paths, making formerly optional
  fields required, removing or renaming response fields, removing enum values,
  changing response status codes) require a major-version plan or a documented
  migration period.
- A change that keeps the spec additive can still change behavior that clients
  rely on, for example returning 404 or 409 where the same request used to return
  500. Record it on the version's upgrade page (see section 8).
- When the spec changes, regenerate the SDKs and update integration tests that
  use generated clients. Follow `.claude/skills/sdk-update/SKILL.md`.
- Run `validate-openapi.yaml` locally before opening a PR that touches the spec.

### What to update when this area changes

- `common/src/main/resources/META-INF/openapi.json`
- Generated Java interfaces (rebuild `common/`)
- Generated SDKs (`go-sdk/`, `python-sdk/`, `typescript-sdk/`, `java-sdk/`)
- The version's upgrade page, if clients can observe the change
- This guide, if the compatibility rules themselves change

---

## 2. Operator / CRD compatibility

### Current behavior

- The CRD is defined by the Java model in
  `operator/model/src/main/java/io/apicurio/registry/operator/api/v1/`.
- The CRD is generated at build time by the Fabric8 `crd-generator-apt`
  annotation processor (see `operator/model/pom.xml`).
- Released CRD/install bundles are stored under
  `operator/install/apicurio-registry-operator-<version>.yaml`.
- The operator deployment in those bundles hard-codes matching operand images,
  for example `REGISTRY_APP_IMAGE=quay.io/apicurio/apicurio-registry:3.3.4` in
  `operator/install/apicurio-registry-operator-3.3.4.yaml`.
- Runtime CRD field migrations live in
  `operator/controller/src/main/java/io/apicurio/registry/operator/updater/`, and
  `ApicurioRegistry3Reconciler` runs all of them on every reconcile:
  - `IngressCRUpdater` rewrites `spec.app.host` / `spec.ui.host` to
    `spec.app.ingress.host` / `spec.ui.ingress.host`.
  - `SqlCRUpdater` moves the deprecated `app.sql.dataSource.*` fields to
    `app.storage.sql.dataSource.*`.
  - `KafkaSqlCRUpdater` moves the deprecated `app.kafkasql.*` fields to
    `app.storage.kafkasql.*`.
- The deprecated fields stay in the CRD schema, described as `DEPRECATED: Use the
  app.storage.type and app.storage.sql / app.storage.kafkasql fields instead`, so
  existing CRs that use them are still accepted.

### Proposed policy

- **Never remove a field from a served CRD version.** OLM v1's upgrade-safety
  preflight (`existingFieldRemoval`) rejects *any* removal of a field from a
  served CRD version, not just within some grace period, and fails the
  upgrade outright: #10318 had to revert a field removal because it left
  `ClusterExtension` installs stuck on the old version. To retire a field,
  add a new CRD version with a conversion webhook instead of removing it from
  the existing one.
- The Build Operator job checks these rules on every operator PR. Its "Check CRD compatibility" step (`operator/scripts/crd-compat.sh`) runs crdify against the latest released install file and fails on any change that the OLM v1 version CI installs (`OLM_V1_VERSION`) would reject. A deliberate break is accepted by listing it in `operator/install/crd-compat-accepted-<version>.txt`. `operator/scripts/README.md` describes the check and its known gap.
- When a field is replaced, keep the old field in the CRD schema and add a
  migration updater under
  `operator/controller/src/main/java/io/apicurio/registry/operator/updater/`.
  Note that an updater that prunes a deprecated field's value, rather than
  migrating it, loses data the field held (#10100); prefer migrating it.
- Add or update `operator/controller/src/test/java/io/apicurio/registry/operator/it/CRUpdateITTest.java`
  cases for each migration.
- Do not add new **required** CRD fields unless users can leave them empty and
  receive a sensible default.
- Do not change the semantics of an existing field without changing its name or
  adding a clear version gate.

### What to update when this area changes

- `operator/model/src/main/java/io/apicurio/registry/operator/api/v1/spec/*.java`
- `operator/controller/src/main/java/io/apicurio/registry/operator/updater/*`
- `operator/controller/src/test/java/io/apicurio/registry/operator/it/CRUpdateITTest.java`
- `operator/install/apicurio-registry-operator-<version>.yaml` (generated, but
  reviewed before release)
- User docs: `docs/modules/ROOT/pages/getting-started/assembly-operator-config-reference.adoc`

---

## 3. Configuration compatibility

### Current behavior

- Registry configuration properties are declared with `@ConfigProperty` and
  documented with `@Info` in the `app` module (e.g. `RestConfig.java`,
  `AuthConfig.java`, `ElasticsearchSearchConfig.java`).
- The `@Info` annotation lives in
  `config-index/definitions/src/main/java/io/apicurio/common/apps/config/Info.java`.
- It supports `category`, `description`, `availableSince`, `experimental`,
  `seeAlso`, and `dependsOn`. `seeAlso` and `dependsOn` are declared but not used
  yet (both carry `TODO: Not used in docs yet`), so setting them has no effect on
  the generated documentation.
- `@Info` has no deprecated or renamed flag. Deprecation is handled at runtime
  instead, by `app/src/main/java/io/apicurio/registry/config/DeprecatedPropertiesCheck.java`,
  with a warning-first two-phase lifecycle:
  - **Deprecated:** if the old property is set, startup logs a WARN that names the
    replacement and the version it will be removed in. Both properties work; if
    both are set, the replacement wins, with a warning. A property with no
    replacement can carry a note that says what becomes of it meanwhile.
  - **Removed:** if the old property is still set, startup logs an ERROR and fails.
  - Each deprecated property is one `DeprecatedPropertyDef` entry in that class.
- Experimental boolean properties are gated globally by
  `apicurio.features.experimental.enabled`, enforced by
  `app/src/main/java/io/apicurio/registry/config/ExperimentalFeaturesConfig.java`.
- The configuration reference document
  `docs/modules/ROOT/partials/getting-started/ref-registry-all-configs.adoc`
  is generated by
  `docs/config-generator/src/main/java/io/apicurio/registry/docs/GenerateAllConfigPartial.java`
  from Jandex.
- `.claude/rules/config-properties.md` is the project convention for new
  properties, including the deprecation lifecycle.

### Proposed policy

- Do not rename existing configuration keys in place. To replace a key, add the
  new key, keep the old one working, and register the old one in
  `DeprecatedPropertiesCheck` with its replacement, the version it was deprecated
  in, and the version it will be removed in. Remove it only in that version,
  usually the next major.
- When a property stops having any effect, deprecate it with a note rather than
  deleting it, so that users who still set it get a warning instead of silence.
- **Exception for experimental features.** A property of an experimental feature
  (one marked `@Info(experimental = true)`, or one read only by a feature behind
  the gate) can be renamed or removed in a minor release without a deprecation
  period, because users had to opt in. Still register the old name in
  `DeprecatedPropertiesCheck` as removed, with its replacement or a note, so that
  a configuration that still sets it fails at startup with that message instead
  of starting with the property silently ignored. List it on the version's
  upgrade page. Once the feature graduates (see
  [Experimental features](#5-experimental-features)), its properties follow the
  rules above. For example, 3.3.0 removed six GitOps and KubernetesOps properties
  while both were experimental, without registering them; they are registered as
  removed in 3.4.0, when GitOps graduates
  ([#11101](https://github.com/Apicurio/apicurio-registry/issues/11101)).
- Do not change default values unless that is the explicit goal of the PR and is
  called out on the version's upgrade page.
- Mark every new `@ConfigProperty` with `@Info` and an accurate
  `availableSince` version.
- Mark experimental properties with `@Info(experimental = true)` and require the
  global experimental gate.
- When changing a property, regenerate the config docs:
  `./mvnw clean install -pl :apicurio-registry-config-generator -am -DskipTests`
  and commit the updated `ref-registry-all-configs.adoc`.

### What to update when this area changes

- The relevant `*Config.java` class in `app/src/main/java/...`
- `app/src/main/java/io/apicurio/registry/config/DeprecatedPropertiesCheck.java`
  when a property is deprecated or removed
- `app/src/main/resources/application.properties` if the default must be set there
- `docs/modules/ROOT/partials/getting-started/ref-registry-all-configs.adoc`
- The version's upgrade page, for deprecations and changed defaults
- This guide, if the property rules change

---

## 4. Database migrations

### Current behavior

- The SQL storage layer is forward-only. The current DB version is stored in
  `app/src/main/resources/io/apicurio/registry/storage/impl/sql/db-version`.
- Upgrade scripts live in
  `app/src/main/resources/io/apicurio/registry/storage/impl/sql/upgrades/<version>/<dbtype>.upgrade.ddl`.
- Advanced data migrations are implemented as Java classes implementing
  `IDbUpgrader` in
  `app/src/main/java/io/apicurio/registry/storage/impl/sql/upgrader/`. An upgrade
  script runs one with an `UPGRADER:<class name>;` line.
- On startup, `AbstractSqlRegistryStorage` checks the DB version and runs
  `upgradeDatabaseRaw(...)` if it is behind. It throws an error if an older
  Registry binary is started against a newer DB schema.
- There are **no** downgrade scripts.
- PR validation (`.github/scripts/pr-validation.js`) fails a PR that changes an
  existing upgrade script, because released databases have already run it. A
  maintainer can accept such a change with the `db-upgrade/change-approved` label.
- End-user documentation in
  `docs/modules/ROOT/pages/getting-started/assembly-versioning-support-policy.adoc`
  already states that downgrades are unsupported and that users must restore
  from backup.

### Proposed policy

- Keep schema changes additive. New columns should be nullable or have defaults
  that older code can ignore.
- Do not drop or rename columns, tables, or constraints unless the old schema is
  no longer supported by any supported minor version.
- When data backfills are required, provide an `IDbUpgrader` implementation and
  add a test for the upgrade path.
- Never commit manual rollback scripts. The recovery path is: stop Registry,
  restore the pre-upgrade database backup, deploy the previous version.
- Document any migration that users can notice on the version's upgrade page:
  one that changes or deletes data, adds a constraint that existing data has to
  satisfy, or can take a long time on a large database.

### What to update when this area changes

- `app/src/main/resources/io/apicurio/registry/storage/impl/sql/db-version`
- `app/src/main/resources/io/apicurio/registry/storage/impl/sql/upgrades/<new-version>/<dbtype>.upgrade.ddl`
- `app/src/main/java/io/apicurio/registry/storage/impl/sql/upgrader/*` if data
  migration is needed
- The base DDLs for a fresh install,
  `app/src/main/resources/io/apicurio/registry/storage/impl/sql/{h2,postgresql,mysql,mssql}.ddl`,
  and the `db_version` row they seed. These are loaded once, instead of the
  upgrade scripts, so a new install must already reflect the latest schema.
- Storage variant test coverage for all SQL dialects (H2, PostgreSQL, MySQL, MSSQL)
- The version's upgrade page, as above

---

## 5. Experimental features

### Current behavior

- The global experimental gate is `apicurio.features.experimental.enabled`.
- Boolean experimental properties are auto-discovered at build time from
  `@Info(experimental = true)`. Non-boolean experimental features (e.g.,
  `apicurio.storage.kind=gitops` or `kubernetesops`) are checked explicitly in
  `ExperimentalFeaturesConfig.validate()`.
- The GitOps storage README at
  `app/src/main/java/io/apicurio/registry/storage/impl/gitops/README.md` states
  that the data format (`*-v0`) may change in future releases.
- There is no graduation or deprecation mechanism for experimental features
  beyond removing the `experimental` flag and updating documentation.

### Proposed policy

- New features that are not yet API-, schema-, or data-format-stable must be
  marked experimental.
- Keep experimental features gated until:
  - the data format is declared stable,
  - the configuration surface is declared stable,
  - the feature is covered by tests for all relevant storage/deployment variants,
  - user documentation exists.
- When an experimental feature graduates, remove `@Info(experimental = true)` and
  update the description, release notes, and user docs. Do not change the
  configuration key unless absolutely necessary; just remove the gate.
- Before removing or changing an experimental feature, announce it in the
  release notes because users may have enabled the gate.
- Its configuration properties may be renamed or removed without a deprecation
  period, but the old names are still registered as removed; see the exception in
  [Configuration compatibility](#3-configuration-compatibility).

### What to update when this area changes

- The relevant `@ConfigProperty`/`@Info` definitions
- `app/src/main/java/io/apicurio/registry/config/ExperimentalFeaturesConfig.java`
  if a non-boolean experimental feature is added
- `docs/modules/ROOT/partials/getting-started/ref-registry-all-configs.adoc`
- User docs for the feature
- Release notes

---

## 6. Operator ↔ Registry compatibility

### Current behavior

- The operator does not select a Registry version dynamically. It uses the
  container images provided by environment variables:
  `REGISTRY_APP_IMAGE`, `REGISTRY_UI_IMAGE`, `REGISTRY_GITOPS_SYNC_IMAGE`, and
  `REGISTRY_CONSOLE_PLUGIN_IMAGE`.
- These values are set in the released install YAML to the same version as the
  operator (e.g., operator 3.3.4 ships with operand images tagged 3.3.4).
- `operator/controller/src/main/java/io/apicurio/registry/operator/Configuration.java`
  reads `registry.app.image`, `registry.ui.image`, etc., falling back to
  `related.image.registry.app.image`.
- The `registry.version` property is used only for logging and Kubernetes labels,
  not for image selection.
- There is no runtime compatibility matrix or capability check between the
  operator and the operand.
- Advanced users can override the operand image through
  `spec.(app/ui).podTemplateSpec.spec.containers[name=...].image`, but
  `operator/controller/README.md` explicitly marks this as **not recommended**.

### Proposed policy

- Treat the operator and its operand images as a single release unit. The
  released install YAML is the supported combination.
- Do not override the operand image to an arbitrary version. The operator may
  inject environment variables or create resources based on CRD fields that an
  older or newer Registry version does not understand, and there is no runtime
  validation to catch the mismatch.
- When adding new CRD fields that map to Registry configuration, assume the
  operator will only support Registry versions that understand those keys.
- If a future compatibility matrix is introduced, it belongs here and in the
  operator docs.

### What to update when this area changes

- `operator/controller/src/main/java/io/apicurio/registry/operator/Configuration.java`
- `operator/install/apicurio-registry-operator-<version>.yaml`
- `operator/Makefile` image variables
- `docs/modules/ROOT/pages/getting-started/assembly-deploying-registry-operator.adoc`

---

## 7. Java SPIs and extension points

### Current behavior

Some Java interfaces are implemented outside this repository: by users who add
custom artifact types, or by applications that plug their own strategies into the
serdes. Changing them can break code that this repository never compiles.

- **Artifact types**, in `schema-util/util-provider` (package
  `io.apicurio.registry.types.provider`):
  - `ArtifactTypeUtilProvider`: everything Registry knows about one artifact type
    (detection, validation, compatibility checking, canonicalization,
    dereferencing, references, file extensions).
  - `ArtifactTypeUtilProviderFactory`: looks up the providers. The default
    implementation is `DefaultArtifactTypeUtilProviderImpl`; the app's
    `ArtifactTypeUtilProviderImpl` extends it to load `artifact-types.json`.
  - `ArtifactTypeProviderContributor`: lets an optional module contribute built-in
    types, discovered with `ServiceLoader` from
    `META-INF/services/io.apicurio.registry.types.provider.ArtifactTypeProviderContributor`
    (`schema-util/agents` uses it).
- **Custom artifact type components**: Java classes named in `artifact-types.json`
  implement the interfaces of `schema-util/common`: `ContentAccepter`,
  `ContentValidator`, `CompatibilityChecker`, `ContentCanonicalizer`,
  `ContentDereferencer` and `ReferenceFinder`. The user guide lists them in
  `assembly-custom-artifact-types.adoc`.
- **Serdes**: classes that applications configure by name, in `schema-resolver`
  (`SchemaResolver`, `SchemaParser`, `ArtifactReferenceResolverStrategy`,
  `ReferenceNamingStrategy`) and `serdes/generic/serde-common` (`IdHandler`,
  `ArtifactResolverStrategy`, `FallbackArtifactProvider`). The serdes configuration
  guide, `assembly-configuring-kafka-client-serdes.adoc`, documents the properties
  that name them.

None of these interfaces carry a stability annotation, and no check detects a
binary-incompatible change to them.

### Proposed policy

- Treat the interfaces above as public API.
- Prefer a `default` method when adding a method to an interface, so existing
  implementations keep compiling and working. For example,
  `ArtifactTypeUtilProvider.getFileExtensions()` defaults to an empty set.
- An abstract method added to one of these interfaces is a breaking change for
  implementers. Do it only in a minor release, with the maintainers' agreement, and
  describe on the version's upgrade page what an implementation has to add. 3.4.0
  did this with `ArtifactTypeUtilProviderFactory.getFileExtensionToTypeMap()`.
- Don't rename or remove a method that a serdes property can name a class for
  without a deprecation period.
- A field a subclass can set but that stops being read is a quieter version of the
  same problem: nothing fails, but the override silently stops having an effect.
  3.4.0 did this to `AbstractSchemaResolver.resolveDereferenced`, superseded by the
  per-serializer/deserializer `dereference-schema` properties; deprecate the field
  and say so on the version's upgrade page, the same as a method removal.
- New SPI-style interfaces should say in their Javadoc that they are meant to be
  implemented outside Registry, so the next person changing them knows.

### What to update when this area changes

- The interface and its default implementation
- `assembly-custom-artifact-types.adoc` or `assembly-configuring-kafka-client-serdes.adoc`
- The version's upgrade page, when an implementation has to change

---

## 8. Upgrade notes for users

### Current behavior

- Each minor release that needs it has an upgrade page in the user docs, linked
  from `assembly-versioning-support-policy.adoc`, for example
  `docs/modules/ROOT/pages/getting-started/assembly-upgrading-to-3-4.adoc`.
- Release notes (`release-release-notes.yaml`) list the milestone's issues by
  `type/bug` and `type/enhancement`. There is no breaking-change label or section,
  so they don't surface upgrade impact on their own.

### Proposed policy

- When a change affects users who upgrade, add an entry to the upgrade page of the
  version it ships in, in the same PR. Create the page if the version doesn't have
  one yet. This covers:
  - REST API or serdes behavior that clients can observe
  - CRD fields that are deprecated, migrated or removed
  - configuration properties that are deprecated or removed, and changed defaults
  - database upgrades that change or delete data, add constraints, or run long
  - SPI changes that implementations have to follow
  - limits or validation that start rejecting what used to be accepted
- Write each entry for a user: what changed, who is affected, and what to do.
  Link the issue or PR.
- A change that only adds something opt-in, such as a new endpoint or a new
  property with a default that keeps the old behavior, doesn't need an entry.

---

## 9. Reviewer checklist

When reviewing a PR, check the compatibility impact of the affected areas:

- [ ] **REST API:** Does the PR change `openapi.json`? If so, are changes
      additive? Are SDKs regenerated? Does a response change for requests that
      clients already send?
- [ ] **Operator / CRD:** Does the PR remove or rename CRD fields? If so, is a
      migration updater provided and tested in `CRUpdateITTest`?
- [ ] **Configuration:** Does the PR rename or change defaults for existing
      properties? Is a deprecated property registered in
      `DeprecatedPropertiesCheck`? Are `@Info` annotations and the generated config
      docs updated?
- [ ] **Database:** Does the PR add or modify SQL schema? Are forward-only
      migration scripts and any Java upgraders provided for all SQL dialects?
- [ ] **Experimental features:** Is the feature marked experimental? Is the gate
      honored? Is graduation documented?
- [ ] **Operator ↔ Registry:** Does the PR change the environment variables or
      CRD fields the operator maps to the operand? If so, is the operand version
      coupling documented?
- [ ] **Java SPIs:** Does the PR add an abstract method to, or change, an interface
      that is implemented outside Registry?
- [ ] **Upgrade notes:** If any of the above affects users who upgrade, does the
      PR add an entry to the version's upgrade page?
- [ ] **Deterministic IDs:** Does the PR touch `DeterministicIdGenerator`,
      `yamlToJson()`, a `ContentCanonicalizer`, or bump a Jackson/SnakeYAML
      dependency? If so, does `DeterministicIdGeneratorTest`'s pinned output
      still match? See
      [Deterministic ID stability](#11-deterministic-id-stability-gitops--kubernetesops-polling-storage).

---

## 10. Related documentation and conventions

- User-facing versioning and support policy:
  `docs/modules/ROOT/pages/getting-started/assembly-versioning-support-policy.adoc`
- Upgrading to 3.4.0:
  `docs/modules/ROOT/pages/getting-started/assembly-upgrading-to-3-4.adoc`
- v2 → v3 migration guide:
  `docs/modules/ROOT/pages/getting-started/assembly-migrating-registry-v2-v3.adoc`
- Schema compatibility modes (for artifact content, not project compatibility):
  `docs/modules/ROOT/pages/getting-started/assembly-registry-compatibility-modes.adoc`
- Custom artifact types:
  `docs/modules/ROOT/pages/getting-started/assembly-custom-artifact-types.adoc`
- GitOps storage guide (deterministic ID pinning procedure):
  `docs/modules/ROOT/pages/getting-started/assembly-configuring-gitops-storage.adoc`
- Configuration property conventions:
  `.claude/rules/config-properties.md`
- SDK update workflow:
  `.claude/skills/sdk-update/SKILL.md`
- Contributor checklist: `CLAUDE.md`
- Automated code reviewer prompt: `.claude/agents/code-reviewer.md`

---

## 11. Deterministic ID stability (GitOps / KubernetesOps polling storage)

### Current behavior

- With `apicurio.polling-storage.deterministic-ids-enabled=true` (the default),
  `contentId` and `globalId` are generated by
  `app/src/main/java/io/apicurio/registry/storage/impl/polling/DeterministicIdGenerator.java`
  whenever a `*.registry.yaml`/ConfigMap file doesn't specify one explicitly.
  `globalId` is a SHA-256 of the artifact-version coordinates
  (`groupId\0artifactId\0version`); `contentId` is a SHA-256 of the **content
  bytes as they are about to be stored**, both truncated to a `long` and mapped
  into the upper half of the positive range, so they never collide with an
  explicit, user-assigned ID.
- These IDs are not an internal implementation detail: with
  `deterministic-ids-enabled` (the default), serializers write them into every
  message they produce. Once a message exists with an ID embedded in it, that ID
  has to keep resolving to the same content indefinitely — there is no way to
  retroactively fix an ID that has already shipped in production traffic.
- `contentId`'s input is **not simply the source file's bytes**. In
  `AbstractPollingDataSourceManager.processVersionContent()`, `ContentTypeUtil.yamlToJson()`
  runs for any file whose content type isn't YAML *and* whose trimmed content passes
  `ContentTypeUtil.isParsableYaml()` -- which explicitly rejects content starting with
  `{` or `<` (JSON objects and XML). In practice this means most `.avsc`/`.json`
  files, being JSON objects, are hashed as committed, same as `.yaml`/`.yml` files; the
  conversion only reaches content written in genuine YAML syntax that isn't
  JSON-object- or XML-shaped (uncommon for schema files, but possible, e.g. a file with
  no recognized extension). Where it does apply, `contentId` is computed on the
  conversion's output, not on the file as committed to the repository.
- That conversion step was written to normalize input formats for storage, not
  to be a stable, versioned hashing contract. Its exact byte-for-byte output
  depends on the Jackson/SnakeYAML versions in use. A dependency bump that
  changes field ordering, whitespace, or number formatting in that output
  changes `contentId` for every file it affects — silently, with no test
  currently checking the actual values, only that the same input keeps
  producing the same output (`DeterministicIdGeneratorTest`).
- `globalId`'s input is a fixed string of coordinates with no such conversion
  step, so it doesn't carry this specific risk.
- `contentHash` (used for load-time deduplication, and by `getContentByHash()`)
  is computed on the same post-conversion bytes as `contentId`, so it carries
  the identical risk — it's a different encoding of the same unstable input,
  not a safer alternative. `canonicalHash` runs the content through the
  artifact type's `ContentCanonicalizer` first (see
  [Java SPIs and extension points](#7-java-spis-and-extension-points)), which
  for types with a real canonicalizer is specifically designed to absorb this
  kind of formatting noise — but `canonicalizeContent()` silently falls back to
  the uncanonicalized content on any exception, re-introducing the exact same
  risk for artifact types without one, with only a debug-level log to show it
  happened.

### Proposed policy

- **Never change what `DeterministicIdGenerator.contentId()`/`globalId()`
  hash, or how they map the hash to an ID**, without a new, explicitly
  versioned ID scheme and a documented migration path — the same category of
  change as the `v0`→`v1` data format migration. A silent behavior change here
  is indistinguishable, for someone already relying on it, from a corrupted
  release.
- **Don't change `ContentTypeUtil.yamlToJson()`'s byte-for-byte output** for
  inputs it already accepts, including transitively through a dependency
  upgrade (Jackson, SnakeYAML). Before bumping either, run
  `DeterministicIdGeneratorTest` and check its output against the values
  recorded there, not just that the test still passes self-consistently.
- Before any dependency upgrade that touches YAML/JSON (de)serialization, check
  whether it's reachable from `yamlToJson()` or from a registered
  `ContentCanonicalizer`, and treat a detected change in either as a
  compatibility break requiring the policy above, not a routine dependency
  bump.
- If GitOps/KubernetesOps ever move `contentId` to a canonical-hash basis to
  reduce this risk, that is itself a new, versioned ID scheme under the first
  bullet — not a transparent fix, since it changes the IDs of content already
  relying on the current scheme. It also doesn't eliminate the risk on its own:
  a canonicalizer bug fix becomes a new source of drift, and artifact types
  without a canonicalizer inherit the original risk through the fallback above.
- Worth considering for later: a CLI command to re-pin a version's `contentId`/
  `globalId` (and rewrite the corresponding `content-v1`/`artifact-v1` files)
  would make the manual pinning procedure in the user docs less error-prone,
  and the same mechanism would be reusable if the GitOps file format itself
  ever needs a migration tool (e.g. a future `v2` data format). Not started;
  no issue filed yet.

### What to update when this area changes

- `app/src/main/java/io/apicurio/registry/storage/impl/polling/DeterministicIdGenerator.java`
- `app/src/main/java/io/apicurio/registry/storage/impl/polling/AbstractPollingDataSourceManager.java`
  (`processVersionContent()`, the `yamlToJson()` call site and `resolveContentId()`)
- `app/src/test/java/io/apicurio/registry/storage/impl/polling/DeterministicIdGeneratorTest.java`
  (pinned expected values)
- `app/src/test/java/io/apicurio/registry/storage/impl/gitops/GitOpsDeterministicIdConversionTest.java`
  (pinned expected `contentId` values from the real GitOps load path, covering both sides of the
  `yamlToJson()` conversion boundary — update its fixture under
  `app/src/test/resources/git/deterministic-id-conversion/` too if the conversion output changes)
- `docs/modules/ROOT/pages/getting-started/assembly-configuring-gitops-storage.adoc`
  and `assembly-configuring-kubernetesops-storage.adoc` (the ID-pinning procedure)
- The version's upgrade page, if a dependency bump is found to change either
  output

