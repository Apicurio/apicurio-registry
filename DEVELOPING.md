# Developing Apicurio Registry

This guide covers building Apicurio Registry from source, the available build options,
running the tests, and configuring your IDE.

For the contribution process, legal requirements, PR guidelines, and versioning policy,
see [CONTRIBUTING.md](CONTRIBUTING.md). For a quick start and end-user documentation, see
the [README](README.md) and the
[Apicurio Registry documentation site](https://www.apicur.io/registry/docs/).

## Build Configuration

**Build requirement:** JDK 21 or newer is required to build the project (the build tooling, e.g. Checkstyle, needs a Java 21+ runtime). Client-side artifacts (SDKs, SerDes, Maven plugin and other libraries) still target Java 17; the server (`app`, `authz`) and the operator target Java 21.

This project supports several build configuration options that affect the produced executables.

By default, `mvn clean install` produces an executable JAR with the *dev* Quarkus configuration profile enabled. Its default storage is SQL on an in-memory H2 database, so data is lost on restart.

A single artifact runs every storage variant. Two properties select it:

| Property | Env. variable | Values | Default |
|---|---|---|---|
| `apicurio.storage.kind` | `APICURIO_STORAGE_KIND` | `sql`, `kafkasql`, `gitops`, `kubernetesops` | `sql` |
| `apicurio.storage.sql.kind` | `APICURIO_STORAGE_SQL_KIND` | `h2`, `postgresql`, `mysql`, `mssql` | `h2` |

There is no separate in-memory storage kind: "in-memory" is `sql` with `h2` and the default `jdbc:h2:mem` URL.

### Storage support matrix

| Storage kind | Database | Writes | Status | Unit tests (`verify-unit-tests.yaml`) | Integration tests | Operator `app.storage.type` |
|---|---|---|---|---|---|---|
| `sql` | `h2` (in-memory) | Read/write | Development and testing; not persistent | All shards (default profile) | `h2` groups | Empty (default) |
| `sql` | `postgresql` | Read/write | Supported | `*PostgresqlTest` classes | `postgresql` groups | `postgresql` |
| `sql` | `mysql` | Read/write | Supported | `*MysqlTest` classes | None | `mysql` |
| `sql` | `mssql` | Read/write | Community contributed | `*MssqlTest` classes, skipped on macOS | None | Not supported |
| `kafkasql` | Kafka journal, replayed into the local SQL store (H2 in-memory by default) | Read/write | Supported | `app-kafkasql` shard and `*KafkaSqlTest` classes | `kafkasql` groups | `kafkasql` |
| `gitops` | Git repository, loaded into blue/green H2 stores | Read-only | Supported | `app-gitops` shard | None | `gitops` |
| `kubernetesops` | ConfigMaps, loaded into blue/green H2 stores | Read-only | Experimental | `app-kubernetesops` shard | `kubernetesops` group | `kubernetesops` |

Notes:
- **KafkaSQL local store:** it uses whatever `apicurio.storage.sql.kind` selects. Only the default H2 is tested.
- **GitOps and KubernetesOps:**
  - Starting either one requires `apicurio.features.experimental.enabled=true`. The operator sets it automatically.
  - Their blue/green stores use the SQL statements of `apicurio.storage.sql.kind`, so keep it at `h2`.
  - The GitOps *push mode* is a mode of the `distro/gitops` sidecar that accepts `git push` from CI/CD. The registry never writes back to Git.
- **Read-only mode for any storage:** `apicurio.storage.read-only.enabled` makes any storage reject writes. It defaults to `false` and can be changed at runtime.
- **Registry events:** the SQL outbox events are written only on PostgreSQL and SQL Server. KafkaSQL publishes events to the `apicurio.events.kafka.topic` topic.

Additionally, there are 2 main configuration profiles:
 - *dev* - suitable for development, and
 - *prod* - for production environment.

Runtime configuration options for the produced executables (data source, security, and more)
are documented on the [Apicurio Registry documentation site](https://www.apicur.io/registry/docs/).

## Build Tiers

The project uses a three-tier build system to allow developers to build only what they need:

| Tier        | Flag      | What's included                                         | Use case                           |
|-------------|-----------|--------------------------------------------------------|------------------------------------|
| **Local**   | `-Dlocal` | Core server, Java SDK, schema utilities, serializers — skips javadoc, source JARs, checkstyle, assembly | Quick local development iteration |
| **Default** | *(none)*  | Local + CLI, docs, distribution                         | Normal development                 |
| **Full**    | `-Dfull`  | Default + MCP server, Go SDK, operator, extra utilities | CI builds, releases                |

```bash
# Local: core server + serializers, skip non-essential plugins
./mvnw clean install -Dlocal -DskipTests

# Default: normal development
./mvnw clean install -DskipTests

# Full: everything
./mvnw clean install -Dfull -DskipTests
```

Dev mode:

```bash
cd quarkus-app && ../mvnw quarkus:dev -Dlocal
```

### Server modules

The server is split into three Maven modules:

| Module        | Artifact                        | Contents                                                     |
|---------------|---------------------------------|--------------------------------------------------------------|
| `app`         | `apicurio-registry-app`         | The registry core, as a library. Holds `application.properties`. |
| `agents`      | `apicurio-registry-agents`      | Agent registry features (`io.apicurio.registry.agents..`) and their tests. Depends on `app`; `app` must never depend on it. |
| `quarkus-app` | `apicurio-registry-quarkus-app` | No code. Runs the Quarkus build over `app` and `agents`, producing `quarkus-app/target/quarkus-app/quarkus-run.jar`, the `-all.tar.gz` distribution and, with `-Dfull`, the mutable-jar distribution. |

`app` publishes a test-jar with its test base classes and profiles, which `agents` tests use.
Test beans in it are indexed through `quarkus.index-dependency.app-tests.*` in `agents/pom.xml`.

A version pinned directly in `app/pom.xml` or `agents/pom.xml` (instead of in the root
`dependencyManagement`) does not reach `quarkus-app`, where the Quarkus BOM wins. Repeat such pins
in `quarkus-app/pom.xml` (as done for snakeyaml) and compare
`quarkus-app/target/quarkus-app/quarkus-app-dependencies.txt` before and after the change.

Integration tests and examples are always opt-in via their own profiles:
`-Pintegration-tests`, `-Pexamples`.

## Build Properties

| Property              | Purpose                                                                                  |
|-----------------------|------------------------------------------------------------------------------------------|
| `-Pprod`              | Enables Quarkus *prod* configuration profile (higher logging level, production defaults) |
| `-DskipTests`         | Skip running tests (test sources are still compiled)                                     |
| `-Dmaven.test.skip=true` | Skip compiling and running tests                                                      |
| `-DcliSkipNative`     | Skip CLI native image compilation (no executable is produced, but tests can still run)   |
| `-DskipOperatorTests` | Skip operator tests (default: `true`, requires a running cluster)                        |
| `-Dkiota.binary.folder` | Where the Kiota generator binary is cached (default: inside the local Maven repository) |
| `-Dkiota.system`      | Use a Kiota already on the system instead of downloading one (default: `false`)          |
| `-Dkiota.skip`        | Skip Kiota generation entirely (default: `false`)                                        |

### Kiota generator binary

The Java SDK is generated by [Kiota](https://github.com/microsoft/kiota), and the build
downloads the generator binary from github.com the first time it needs it. That binary is
cached outside the build tree, in your local Maven repository at
`.cache/kiota-binary/<os.detected.classifier>/<kiota.version>/kiota`, so on 64-bit Linux
that is `~/.m2/repository/.cache/kiota-binary/linux-x86_64/<kiota.version>/kiota` for the
version pinned as `kiota.version` in the root pom. On Windows the file is named `kiota.exe`.
Keeping it there means `mvn clean` no longer forces a fresh download on the next build. The
download is a 35 MB compressed archive and the binary it extracts is about 82 MB.

The directory name is the os-maven-plugin classifier, `linux-x86_64`, while the release asset
the plugin downloads for the same machine is named `linux-x64`. The two spell the same
platform differently and neither is a typo. The `kiota.binary.folder` comment in the root pom
says why the path is built that way.

Nothing prunes older versions, so delete `~/.m2/repository/.cache/kiota-binary` to reclaim
the space. A build killed outright partway through the download can also leave a
`kiota-<uuid>.zip` or `kiota-<uuid>.tmp` beside the binary, in the version directory, which
is safe to delete.

Pointing `-Dkiota.binary.folder` at another absolute path works for a local build. Do not
commit one. Only `~/.m2/repository` is cached, so moving the folder back under `target/`
makes every build slower without failing anything, and `scripts/validate-files.sh` runs on
every pull request to catch it.

It checks the root pom's property, the profiles and the `settings.localRepository` anchor
that can move the resolved path while leaving the property reading as expected, the
`os-maven-plugin` extension that substitutes the classifier, `<targetBinaryFolder>` on every
plugin execution in `java-sdk/client` and `java-sdk/client-v2`, and a `-D` on a command line
under `.github/workflows`. Which other routes to the folder are deliberately not checked,
pipeline-wide and local ones separately, is enumerated in one place: the
`kiota.binary.folder` comment in the root pom.

This covers the Java SDK only. `go-sdk/generate.sh` and `python-sdk/kiota-gen.py` each
download their own pinned Kiota version, read from `go-sdk/go-sdk.csproj` and
`python-sdk/python-sdk.csproj` rather than from `kiota.version` in the root pom, into
`go-sdk/target/kiota_tmp` and `python-sdk/kiota_tmp/<version>`. Neither reads
`kiota.binary.folder`. The three pins are independent and currently differ. The Go SDK
Freshness job restores no cache at all, so it fetches the release on every run.

## Dependency Analysis

`dependency:analyze` cannot be run directly over the full reactor: the `app` module
declares a test dependency of type `maven-plugin` on `apicurio-registry-maven-plugin`,
and Maven cannot satisfy `maven-plugin`-typed dependencies from the reactor when
`dependency:analyze` forks `test-compile`. Both commands below carry `-Dfull` to
ensure full reactor coverage (all modules including CLI, operator, Go SDK, etc.). The
`dependency-check` Maven profile works around this by using
[`dependency:analyze-only`](https://maven.apache.org/plugins/maven-dependency-plugin/analyze-only-mojo.html)
instead, which does not fork the build, binding it to the `package` phase instead of
running it as a standalone goal. `analyze-only` requires the classes it inspects to
already be compiled. Binding it to `package` guarantees that, because Maven runs the
normal (non-forked) `compile`, `test-compile`, and `package` phases for every module,
in reactor order, before `analyze-only` runs for that module. This is what actually
gives full reactor coverage. Binding it to an earlier phase such as `validate` was
tried first and failed partway through the reactor (`BUILD FAILURE` at module 46/67),
because sibling modules outside `app`'s own dependency closure hadn't been
compiled/packaged yet and Maven couldn't resolve them as dependencies. The check is
still a two-step procedure:

```bash
# Step 1: build app and its dependency closure so apicurio-registry-maven-plugin
# (and everything else app needs) is installed to the local repository.
./mvnw -T1 install -pl app -am -DskipTests -Dfull -DcliSkipNative -q

# Step 2: run the report-only dependency analysis over the full reactor.
./mvnw -T1 -Pdependency-check package -DskipTests -Dfull -DcliSkipNative
```

The profile configures `analyze-only` with `ignoreNonCompile=true` (ignore
runtime/provided/test/system scopes when flagging unused dependencies) and
`failOnWarning=false` (report only, never breaks the build).

**`-T1` is required**, not optional: `.mvn/maven.config` sets `-T 1C` globally, and a
parallel build interleaves per-module log output, which silently misattributes
warnings to the wrong module. Always pass `-T1` explicitly for both steps when reading
the analyze output.

**Results on the `app` module are false-positive-heavy.** `app` is a Quarkus
application, and Quarkus extensions inject capabilities (e.g. CDI beans, config) at
build time in ways a bytecode-based analyzer cannot see, so `analyze-only` routinely
flags used Quarkus extensions (e.g. `io.quarkus:quarkus-core`, `io.quarkus:quarkus-arc`)
as "used undeclared" or unused. Treat `app` warnings with skepticism and cross-check
before acting on them. See [issue #9136](https://github.com/Apicurio/apicurio-registry/issues/9136)
for background, and [quarkus-extension-analyzer](https://github.com/paoloantinori/quarkus-extension-analyzer)
for a Quarkus-aware alternative that is being explored separately.

## Testing

Unit tests run as part of the normal build (`mvn clean install`). Integration tests
are in a separate module and need to be explicitly enabled:

```bash
# Run default integration tests (smoke + serdes + acceptance)
./mvnw verify -Pintegration-tests -pl integration-tests -am
```

See the [integration tests module](integration-tests/) for test groups, deployment
modes, and detailed usage instructions.

### Byteman concurrency tests

Tests that use Byteman to force a specific thread interleaving live in
`app/src/test-concurrency/java` and are opt-in via `-Pconcurrency-tests`:

```bash
./mvnw test -pl :apicurio-registry-app -Pconcurrency-tests
```

That command also runs the regular `app` suite. To run only the Byteman tests, name them
with `-Dtest=ConcurrentVersionCreationTest,...`.

They sit in their own source root because Byteman is LGPL and may not appear in the
default build. Only the profile adds that root, so a new test put anywhere else will
either fail the license scan or not compile. Put new Byteman tests in
`app/src/test-concurrency/java`. Concurrency tests that do not use Byteman stay in
`app/src/test/java`, because only that root runs in CI.

Every `@WithByteman` class also carries `@BMUnitConfig`, even when it sets nothing. BMUnit
pushes a configuration for each Byteman class but pops it only when that annotation is
present, so without it the next Byteman class in the same JVM fails with "BMUnit test class
configuration pushed without prior pop!".

Two things to expect. An IDE that has not enabled the profile shows these files as
non-source with every symbol unresolved. And no CI workflow activates `-Pconcurrency-tests`, so
these tests run locally only.

Run `clean` when you go back to a build without the profile. The Byteman classes stay in
`app/target/test-classes` from the earlier build, and a later default build does not remove
them.

## Concurrency Considerations

The storage variants handle concurrent writes in fundamentally different ways, and a
number of past bugs in this codebase trace back to assuming the wrong model. Read this
section before changing storage code or adding a write path.

### How each storage variant serializes writes

KafkaSQL serializes journaled mutations. Every storage mutation that goes through the
journal becomes a message sent to Kafka, and a single consumer thread in
`KafkaSqlRegistryStorage` applies those messages one at a time. The applied code is
the same SQL code the plain SQL variant runs, locks and UPSERTs included; journal
order is what removes the submission races, not the absence of those mechanisms: two
concurrent `createArtifactVersion` calls for the same artifact, the race behind
duplicate `versionOrder` values in #9775, are applied in journal order, and so are two
concurrent `setConfigProperty` calls for the same property. Only the apply step is
serialized: checks that run on the request thread before the message is submitted,
such as rule and compatibility validation against the current latest version, can
still race, on KafkaSQL as on plain SQL.

The known exception is `deleteAllExpiredDownloads()`, a maintenance operation that
bypasses the journal and writes directly to the pod's own SQL store from a scheduled
job that runs independently on every pod; it can interleave with consumer-thread
operations. `deleteAllOrphanedContent()` is the opposite by design: it goes through
the journal so every replica applies the deletion at the same position and content ID
allocation stays consistent across replicas; its javadoc carries the reasoning, and
moving it to a direct `sqlStore` write would reintroduce the divergence. Any
`KafkaSqlRegistryStorage` method that writes to the local SQL store directly, through
`sqlStore` or the inherited delegate, after the consumer thread has started is another
exception of the same kind.

Races between a request thread waiting for its message to be applied and the
consumer thread that delivers the result through `KafkaSqlCoordinator` are a different
class of bug, and that coordination is where the KafkaSQL-specific concurrency work
lives.

The plain SQL variant runs each write operation in its own thread, a request thread for
API-driven writes or a scheduler thread for jobs like the reapers, in its own
transaction (content inserts run in an earlier one, see below), against the shared
database, and in a multi-replica deployment from
separate JVMs. No application-level mechanism serializes whole write operations; the
database is the only serialization point. Correctness comes from database isolation
plus explicit row locks, so every new write path needs to name the lock that makes it
safe.

### Row locking in the SQL variant

Version creation takes a lock on the artifact's parent row. The entry points that add a
version to an existing artifact open the transaction and then call
`lockArtifactForVersionWrite`, a no-op update of the artifact's `artifacts` row, taken
only for its lock. It also fails with `ArtifactNotFoundException` when the artifact
does not exist, so it doubles as the existence check. The first version of a new
artifact cannot take that lock, because no artifacts row exists yet; its serialization
comes from the uncommitted insert of the artifacts row, which a concurrent creator of
the same artifact blocks on. The `MAX(versionOrder) + 1` computed inside the
subsequent-version insert therefore cannot run twice against the same state.

The lock is taken on the `artifacts` row rather than on `versions` rows because a lock
on existing version rows does not block the insert of a new version row; the comment in
`createArtifactVersionIfLatest` carries the PostgreSQL-specific reasoning and is the
source to keep in sync with the code. ConcurrentVersionCreationTest, in the Byteman
concurrency-tests section above, exercises exactly this serialization.

Not tied to any one artifact: every create also takes the lock on the single
`sequences` row that allocates the global ID, holding it until commit, and every
concurrent create in the registry queues on it; the content ID allocation has the same
shape. That registry-wide serialization point is what the sizing guide's
write-throughput discussion is about.

`createArtifactVersionIfLatest` additionally re-reads the current maximum `versionOrder`
under lock and fails with `CommitFailedException` if it is not the value the caller read
earlier.

The database enforces `UNIQUE (groupId, artifactId, version)` (`UQ_versions_1`).
`UQ_versions_2` includes `versionOrder`, but it is keyed on `globalId`, which is the
primary key, so the constraint is satisfied by every row and cannot stop two versions
of the same artifact from sharing a `versionOrder`. `UQ_versions_3 (groupId,
artifactId, versionOrder)`, added in upgrade 113, does reject a duplicate
`versionOrder`; its upgrader, `DuplicateVersionOrderUpgrader`, refuses to run over an
existing duplicate. The constraint backstops the parent-row lock, so if you ever see a
duplicate `versionOrder`, treat it as a bug in the locking, not as something to
deduplicate in application code. (The constraint is the hardening #9775 asked for; its
lock-related premise predates the current parent-row lock.)

`setConfigProperty` writes with an UPSERT rather than DELETE followed by INSERT,
because runtime threads update config properties concurrently. Keep new write paths on
UPSERT wherever the row may already exist.

### Content inserts and the orphan reaper

Content is inserted by `ensureContentAndGetId` (in `AbstractSqlRegistryStorage`, shared
by both variants) before the version-creating transaction opens, so a content row is
briefly visible to the scheduled `OrphanedContentReaper` while no version points at it
yet (#9571, fix tracked in #9777). On the plain SQL variant the window is thread
timing: the reaper runs on its own scheduler thread against the same database. On
KafkaSQL the create path carries the content and the version in one journal message,
and the reaper's deletion is journaled too, so journal order protects it; the import
path does not have that protection. `importContent` and `importArtifactVersion` are
separate journal messages, and an export writes every content before any version, so a
reaper deletion can land between an import's content message and its version message
by journal position, the same race mediated by the journal instead of by thread
timing. When it fires, the version message fails its foreign key and the sink logs the
rejection at WARN, and the importer then drops that version with a WARN of its own, so
the symptom is a registry silently missing imported versions. The general rule this
violates: writes that belong together go inside the same `withHandle` nesting.

### The HandleFactory transaction model

`AbstractHandleFactory` keeps at most one JDBC connection per thread per datasource in
a `ThreadLocal`, with autocommit disabled. A top-level `withHandle` call opens the
connection; nested `withHandle` calls on the same thread reuse it and increment a
level counter. Only the outermost call commits or rolls back, and it then closes the
connection, so two sequential (non-nested) `withHandle` calls on one thread are two
separate transactions. Any exception at any nesting level marks the whole handle for
rollback. The `HandleFactory` interface javadoc is the code-side source for these
semantics.

Consequences for new code:

 - A `withHandle` opened inside another one on the same thread joins the same
   transaction. Work done before the outermost `withHandle` starts, or on another
   thread, runs in a different transaction.
 - Row locks taken inside the nesting, such as `lockArtifactForVersionWrite`, are held
   until the outermost `withHandle` finishes. Do not call external systems from inside
   a `withHandle` unless holding the transaction and its locks for that long is
   intended.

### CDI scope is not a lock

An `@ApplicationScoped` bean has one instance, and the CDI container does not serialize
calls to it. Every mutable field on such a bean is shared by all concurrent request
threads. Use a concurrent collection with atomic compound operations, or design the
state away. The OIDC token cache stampede (#9776) was a check-then-act on a shared
map, the KafkaSQL snapshot race #9778 was a lost update on a single-slot field of
`KafkaSqlRegistryStorage`, the coordinator race #9780 was a map TOCTOU, and all three
lived on objects with a single shared instance, whether an `@ApplicationScoped` bean
or a plain class an application-scoped bean created once. Note that `volatile`, which #9778's field already
had, gives visibility, not atomicity; the
pattern to look for is a compound operation, not a missing keyword.

### Make check-and-update atomic on shared maps

The most common concurrency bug in this codebase is check-then-act on a
`ConcurrentHashMap`: `containsKey()` followed by `get()` followed by `put()`. Between
the check and the update another thread wins, and the second `put()` overwrites the
first thread's value. Fold the whole compound operation into `compute()`, `merge()`, or
`computeIfAbsent()`. Keep the function passed to them short and non-blocking, because it
runs under the map's bin lock; a remote load such as a token fetch belongs in a
`CompletableFuture` stored in the map, not in the function, and a future that failed
or expired has to be removed or replaced explicitly. For request/response
coordination across threads, prefer one map
whose value carries the whole operation, such as `Map<UUID, CompletableFuture<...>>`,
over two parallel maps that can disagree.

### Deployment tradeoffs

Deployment tradeoffs between the two variants, including throughput under concurrent
write load, are covered in the operator docs: see the
[high availability guide](docs/modules/ROOT/pages/getting-started/assembly-registry-high-availability.adoc)
and the
[sizing guide](docs/modules/ROOT/pages/getting-started/assembly-registry-sizing-guide.adoc).

## Running with Postgres (docker-compose)

Run Apicurio Registry with Postgres:

 - Compile using `mvn clean install -DskipTests -Pprod` (see `distro/docker/README.md` for building the image)

 - Then create a docker-compose file `test.yml`:
```yaml
version: '3.1'

services:
  postgres:
    image: postgres
    environment:
      POSTGRES_USER: apicurio-registry
      POSTGRES_PASSWORD: password
  app:
    image: apicurio/apicurio-registry:latest-release
    ports:
      - 8080:8080
    environment:
      APICURIO_STORAGE_KIND: 'sql'
      APICURIO_STORAGE_SQL_KIND: 'postgresql'
      APICURIO_DATASOURCE_URL: 'jdbc:postgresql://postgres/apicurio-registry'
      APICURIO_DATASOURCE_USERNAME: apicurio-registry
      APICURIO_DATASOURCE_PASSWORD: password
```
  - Run `docker-compose -f test.yml up`

## Eclipse IDE

Some notes about using the Eclipse IDE with the Apicurio Registry codebase.  Before
importing the registry into your workspace, we recommend some configuration of the
Eclipse IDE.

### Lombok Integration

We use the Lombok code generation utility in a few places.  This will cause problems
when Eclipse builds the sources unless you install the Lombok+Eclipse integration.  To
do this, either download the Lombok JAR or find it in your `.m2/repository`
directory (it will be available in `.m2` if you've done a maven build of the registry).
Once you find that JAR, simply "run" it (e.g. double-click it) and using the resulting
UI installer to install Lombok support in Eclipse.

### Maven Dependency Plugin (unpack, unpack-dependencies)

We use the **maven-dependency-plugin** in a few places to unpack a maven module in the
reactor into another module.  For example, the `app` module unpacks the contents of
the `ui` module to include/embed the user interface into the running application.
Eclipse does not like this.  To fix this, configure the Eclipse Maven "Lifecycle Mappings"
to ignore the usage of **maven-dependency-plugin**.

* Open up **Window->Preferences**
* Choose **Maven->Lifecycle Mappings**
* Click the button labeled **Open workspace lifecycle mappings metadata**
* This will open an XML file behind the preferences dialog.  Click **Cancel** to close the Preferences.
* Add the following section to the file:

```
    <pluginExecution>
      <pluginExecutionFilter>
        <groupId>org.apache.maven.plugins</groupId>
        <artifactId>maven-dependency-plugin</artifactId>
        <versionRange>3.1.2</versionRange>
        <goals>
          <goal>unpack</goal>
          <goal>unpack-dependencies</goal>
        </goals>
      </pluginExecutionFilter>
      <action>
        <ignore />
      </action>
    </pluginExecution>
```

* Now go back into **Maven->Lifecycle Mappings** -> **Maven->Lifecycle Mappings** and click
the **Reload workspace lifecycle mappings metadata** button.
* If you've already imported the Apicurio projects, select all of them and choose **Maven->Update Project**.

### Prevent Eclipse from aggressively cleaning generated classes

We use some Google Protobuf files and a maven plugin to generate some Java classes that
get stored in various modules' `target` directories.  These are then recognized by m2e
but are sometimes deleted during the Eclipse "clean" phase.  To prevent Eclipse from
over-cleaning these files, find the **os-maven-plugin-1.6.2.jar** JAR in your
`.m2/repository` directory and copy it into `$ECLIPSE_HOME/dropins`.
