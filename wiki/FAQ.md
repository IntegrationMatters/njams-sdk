# nJAMS SDK FAQs

## Breaking changes in 6.1

6.1 removes everything that was marked deprecated in 6.0 or earlier, or reduces it in visibility. Code that
already uses the replacements listed under "Deprecations and replacements" in
[What changed in 6.0](#what-changed-in-60) needs no change.

Releases are published to the public nJAMS Maven repository `https://maven.njams.com/public`; add it to your
project's repositories — see [How to get started](#how-to-get-started).

Removed, or reduced to SDK-internal visibility:

- The flat `Njams` facade members and the flat `Job` getters/setters/factory methods, including `Job.end()` and
  `Njams.getSender()`. Use the facet accessors and `Job.end(boolean)`.
- The settings provider/factory layer (`SettingsProviderFactory`, `SettingsProvider`, `Settings`).
- The legacy `com.im.njams.sdk.common.Path` API.
- `AbstractReplayHandler`'s two-argument overloads; the three-argument variants are now abstract.
- The constructor `Njams(Path, String, String, String, ClientSettings)`. Use
  `Njams(Path, String, String, ClientSettings)`.
- The public helpers on the implementation class `JobImpl`. Use the `Job` interface.
- The `JsonSerializerFactory` methods exposing Jackson types. Use `JsonUtils`.
- `ArgosCollector.collect()`, `ShareableReceiver.onInstruction(Instruction, Njams)`,
  `DataMasking.addPatterns(Properties)` and `JsonSerializerFactory.addLocalDateTimeSerializer`.
- The receiver SPI interface `Receiver`, including its `start()` method. A custom transport receiver has to
  extend `AbstractReceiver` and register under that name in `META-INF/services`.

Changed behavior:

- A job that ends after `Njams.stop()` is dropped with a warning instead of being sent.
- Data masking is scoped to the `Njams` instance. With a single instance nothing changes; the static
  `DataMasking` API no longer sees the patterns from settings and configuration. Use
  `njams.configuration().dataMasking()`.
- The built-in JMS factories moved to new packages. A setting that names one of them by its fully qualified class
  name in `njams.sdk.communication.jms.jmsFactory` or `njams.sdk.communication.jms.connectionFactory` no longer
  matches; name it by its SPI name or its simple class name instead. A factory of your own is unaffected — a
  fully qualified name still matches.
- With `njams.sdk.communication.http.user` set, an expired, locked or not yet valid account, or an expired password,
  is rejected by the HTTP transport.
- A client version is mandatory. `Njams` now fails to start when neither a version file nor the constructor
  argument provides one, instead of reporting `unknown` or no version at all — see
  [Where does the client version come from](#where-does-the-client-version-come-from).

### Deprecations in 6.1

- The static, JVM-wide `DataMasking` API is deprecated for removal; use the instance's masker
  `njams.configuration().dataMasking()` (see [How to use data masking](#how-to-use-data-masking)). Patterns
  registered through `DataMasking` still apply to every instance in the JVM until it is removed; the SDK itself no
  longer registers settings or configuration patterns there.

## What changed in 6.0

This section summarizes the changes in 6.0.0 that matter to SDK users when upgrading from 5.x — actual breaking
changes first, then deprecated API replaced by a new equivalent, then other new behavior. Settings-key additions,
changes, deprecations, and removals are **not** repeated here — they are already fully tagged in the settings tables
under [Which settings can I use](#which-settings-can-i-use) (`since`/`changed`/`deprecated`/`removed 6.0.0`) below.

### Breaking changes

- **Maven coordinates changed.** The groupId changed from `com.faizsiegeln` to `com.salesfive.njams`, and every
  artifactId dropped the `4` (e.g. `njams4-sdk-root` → `njams-sdk-root`). Update your dependency declarations when
  upgrading.
- **Custom `Serializer<T>` implementations must migrate.** The interface's abstract method changed from
  `serialize(T object)` returning `String` to `serialize(T object, int sizeLimit)` returning a `SerializerResult`
  (the serialized value plus a mandatory `truncated` flag); `serialize(T object)` is now a `default` method that
  delegates to it. Any custom serializer registered via `njams.serializers().add(...)` before 6.0.0 must implement
  the new method.
- **`XpathContext.getDoc()`/`setDoc(...)` signature changed** from Saxon's `net.sf.saxon.om.NodeInfo` to
  `javax.xml.transform.Source`, since Saxon is shaded (`net.sf.saxon` → `com.im.saxon`) and `NodeInfo` is no longer
  reachable by SDK consumers. Affects custom XPath-based data-extract implementations.
- **`njams.sdk.discardpolicy` default changed** from `none` to `discard` — see the
  [General SDK Settings](#general-sdk-settings) table below.
- **Default `ProcessModelLayouter` changed** to `CommonBfsModelLayouter` — see
  [How to modify the process model view (SVG)](#how-to-modify-the-process-model-view-svg) below.

### Deprecations and replacements

| Deprecated                                                                                  | Replacement                                                                                     | Notes                                                                                                                                                                              |
|-----------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Most flat methods on `Njams` (e.g. `getClientPath()`, `setProcessDiagramFactory(...)`, `addArgosCollector(...)`, `getJob(id)`, `getLogMode()`) | Facet accessors: `metadata()`, `model()`, `jobs()`, `argos()`, `replay()`, `features()`, `commands()`, `serializers()`, `configuration()` | E.g. `setProcessDiagramFactory(f)` → `model().setDiagramFactory(f)`; `addArgosCollector(c)` → `argos().add(c)`. Marked `forRemoval = true`.                                        |
| Most flat getters/setters on `Job` (e.g. `getActivities()`, `getBusinessObject()`/`setBusinessObject(...)`, `getAttribute(name)`) | Facet accessors: `activities()`, `attributes()`, `metadata()`, `properties()`, `tracing()`        | E.g. `getActivities()` → `activities().getAll()`; `getAttribute(name)` → `attributes().get(name)`. Marked `forRemoval = true`.                                                    |
| `com.im.njams.sdk.common.Path`                                                                | `com.im.njams.sdk.Path`                                                                           | The new type guarantees path uniqueness, immutability, and thread-safety. `Path.of(oldPath)` and `path.toLegacyPath()` exist only as temporary converters for migration — both are themselves deprecated. Replace old `Path` instances with the new type rather than converting back and forth. |
| Settings provider/factory mechanism (`SettingsProviderFactory`, `SettingsProvider` and its built-ins, `Settings`) | `ClientSettings`, `HierarchicalSettings`                                                          | See [Migrating from the deprecated provider/factory mechanism](#migrating-from-the-deprecated-providerfactory-mechanism) below for the full mapping.                             |
| `SimpleProcessModelLayouter`                                                                   | `CommonBfsModelLayouter` (now the default — see the breaking changes above)                       | Does not correctly handle parallel branches, multiple start activities, or groups with more than one start activity.                                                              |
| `JsonSerializerFactory` methods that expose Jackson types (`getFastMapper()`, `getDefaultMapper()`, `createDefaultMapper(...)`, `addSerializer(...)`, `getMapper(...)`, `createDefaultWriter()`, `createWriter(...)`) | `JsonUtils` for general JSON serialization/parsing needs                                          | Jackson is shaded in the packaged jar, so these Jackson-typed signatures are no longer usable by SDK consumers. Not marked for removal.                                            |
| `Job.getRunningActivityByModelId(id)`                                                          | `job.activities().getByModelId(id)`                                                                | The activity added last for a model is normally the one still running, so filtering by running status is redundant. Marked `forRemoval = true`.                                   |
| `Job.flush()` / `Job.timerFlush(...)`                                                          | *(none — no supported way to force an extra flush)*                                                | See [How does the SDK control sending messages to nJAMS Server](#how-does-the-sdk-control-sending-messages-to-njams-server) below. Marked `forRemoval = true`.                    |
| `Job.getCompletedActivityByModelId(id)`                                                        | *(none — not reliable)*                                                                            | A completed activity is removed from the job once it has been sent, so whether this still finds one depends on flush timing. Keep your own reference if you need it afterward. Marked `forRemoval = true`. |

### New guarantees since 6.0.0

- **`Job`/`Activity`/`Group` thread-safety contract.** Before 6.0.0 there was no thread-safety guarantee at all for
  these runtime classes. See [Can a single job be used from multiple threads](#can-a-single-job-be-used-from-multiple-threads) below.
- **Bounded, backgrounded startup connection.** `Njams.start()` no longer blocks indefinitely, and the connection
  attempt starts in the background as soon as the `Njams` instance is constructed. See
  [What happens when the communication backend is unreachable at startup](#what-happens-when-the-communication-backend-is-unreachable-at-startup) below.

## How to get started

The core lifecycle of any nJAMS client built on this SDK is: define your process model(s), start the client, execute
jobs, then stop the client on shutdown.

1. Add the SDK as a dependency to your project (see [Releases](https://github.com/IntegrationMatters/njams-sdk/releases)
   for available versions). Since 6.1.0, releases are available from the public nJAMS Maven repository
   `https://maven.njams.com/public`, which has to be added to your project's repositories.
2. Instantiate `Njams` with your client path, version, category, and [startup settings](#how-to-provide-startup-settings-to-njams)
   (see below).
3. Define a `ProcessModel` via `njams.model().create(path)`, adding `ActivityModel`s and the transitions between them.
4. Call `njams.start()`.
5. For each process execution, create a `Job` from the `ProcessModel`, record its activities, and call `job.end(true)`.
6. Call `njams.stop()` when your application shuts down.

```java
Path clientPath = Path.of("Domain", "Deployment", "MyClient");
Njams njams = new Njams(clientPath, "1.0.0", "MyTechnology", settings);

Path processPath = clientPath.getOrCreateChild("Processes", "MyProcess");
ProcessModel process = njams.model().create(processPath);
ActivityModel start = process.createActivity("start", "Start", "startType");
start.setStarter(true);
ActivityModel end = start.transitionTo("end", "End", "endType");

njams.start();

Job job = process.createJob();
job.start();
Activity startActivity = job.activities().create(start).build();
Activity endActivity = startActivity.stepTo(end).build();
job.end(true);

njams.stop();
```

See the [sample client](https://github.com/IntegrationMatters/njams-sdk/tree/master/njams-sdk-sample-client/src/main/java/com/faizsiegeln/test)
for complete, runnable examples covering all SDK features.

## Where does the client version come from

The client version is reported to nJAMS Server in every project, log and trace message. It comes from one of two
sources:

1. An optional **`client.version`** file on the classpath. At startup the SDK reads the resource if it's present and 
   takes the client version from the property `client.version`. A client implementation
   can add a `client.version` whose values are filled in by its build:

   ```properties
   client.version=${project.version}
   ```
   This information and all additional lines are printed in the SDK's startup banner for information only, except keys 
   that start with an underscore (`_`) character.

2. The **`version` argument** of the `Njams` constructor.

A version file wins over the constructor argument. If neither provides a non-empty value, `Njams` fails to start
with an `NjamsSdkRuntimeException` — the version is mandatory.

The former property spelling `clientVersion` is still read, so existing version files keep working, but it logs a
deprecation warning at startup. Rename it to `client.version` to get rid of the warning.

## How to provide startup settings to nJAMS

nJAMS is configured at startup through a `ClientSettings` instance that you pass to the `Njams` constructor.
`ClientSettings` is a key/value view over your configuration (transport selection, flush tuning, data masking,
Argos, …); the available keys are listed in the tables further down.

### Obtaining a ClientSettings instance from a single source

`ClientSettings` provides static factory methods — pick the one matching where your configuration comes from:

| Factory method                                           | Use when your configuration is…                                                                            |
|----------------------------------------------------------|------------------------------------------------------------------------------------------------------------|
| `ClientSettings.from(Map<String, String>)`               | held in an in-memory map                                                                                   |
| `ClientSettings.from(Properties)`                        | a `java.util.Properties` object (e.g. one you loaded from a file or resource)                              |
| `ClientSettings.fromSystemProperties(Predicate<String>)` | taken from JVM system properties; the predicate selects which keys are visible (pass `null` to accept all) |

All three return a live view: changes to the backing map/properties remain visible through the returned`ClientSettings`.

### Combining multiple sources (HierarchicalSettings)

When configuration comes from several places — a config file, system properties, environment variables, built-in
defaults — use `HierarchicalSettings`. It is a `ClientSettings` that consults an ordered list of named layers and, for
each key, returns the value from the **first** layer that defines it. Writes are applied only to the base (first) layer.

Build it with the fluent builder. List layers from highest priority to lowest, with defaults last so they only apply
when no other layer provides the key:

```java
ClientSettings settings = HierarchicalSettings.from(fileProperties).withName("config.properties")
    .andThenSystemProperties().withPrefixFilter("njams.")
    .andThenEnvironmentVariables().withPrefixFilter("NJAMS_")
    .andThen(defaultProperties).withName("defaults")
    .build();
```

- Start the chain with `from(ClientSettings)`, `from(Map)`, `from(Properties)`, or `fromEmpty()` for an in-memory base.
  The base layer is the only one that receives writes.
- Add further layers with `andThen(...)` (a `ClientSettings`, `Map`, or `Properties`), `andThenSystemProperties()`, or
  `andThenEnvironmentVariables()`.
- System-property and environment layers can be narrowed with `withPrefixFilter(...)` and/or `withRegexFilter(...)` (
  combined with AND); filters match the actual storage key (the system-property or environment-variable name).
- Earlier layers win, so list your most specific overrides first and the defaults layer last as a fallback.

**Environment variables.** The environment layer resolves the SDK's dotted property keys from their upper-snake-case
environment equivalents — e.g. reading `njams.sdk.communication` looks up the environment variable
`NJAMS_SDK_COMMUNICATION` — so you keep using the same `njams.sdk.*` keys throughout your code regardless of source.

### Starting nJAMS with it

```java
// 1. Assemble the configuration as key/value pairs.
Properties props = new Properties();
props.setProperty(NjamsSettings.PROPERTY_COMMUNICATION, "HTTP");
// … further transport and SDK settings (see the tables below) …

// 2. Wrap them in a ClientSettings instance.
ClientSettings settings = ClientSettings.from(props);

// 3. Pass the settings to the Njams constructor and start the client.
Njams njams = new Njams(new Path("Domain", "Deployment", "MyClient"), "1.0.0", "BW6", settings);
njams.start();
```

### Migrating from the deprecated provider/factory mechanism

> <kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">removed 6.1.0</kbd> The settings
*provider/factory* mechanism (`SettingsProviderFactory`, the `SettingsProvider` interface and its built-in
implementations, the `Settings` class and the `njams.sdk.settings.*` provider properties) has been removed. Obtain a
`ClientSettings` instance from the factory methods described above instead; the `njams.sdk.settings.*` properties no
longer have any effect.

| Removed provider          | Replacement                                                                                                                                                                  |
|---------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `memory`                  | `ClientSettings.from(map)` or `ClientSettings.from(properties)`                                                                                                              |
| `systemProperties`        | `ClientSettings.fromSystemProperties(filter)`, or an `andThenSystemProperties()` layer in `HierarchicalSettings`                                                             |
| `file` / `propertiesFile` | load the file yourself (e.g. `Properties.load(...)`) and wrap it with `ClientSettings.from(properties)`; combine with other sources via `HierarchicalSettings` if needed     |

The `propertiesFile` provider's *parent file* (properties in the child file override those in the parent) corresponds to
a lower-priority layer of a `HierarchicalSettings`:

```java
Properties child = new Properties();
try (InputStream in = Files.newInputStream(Paths.get("config.properties"))) {
    child.load(in);
}
Properties parent = new Properties();
try (InputStream in = Files.newInputStream(Paths.get("parent.properties"))) {
    parent.load(in);
}
// The first layer wins, so list the child first and the parent as fallback.
ClientSettings settings = HierarchicalSettings.from(child).withName("config.properties")
    .andThen(parent).withName("parent.properties")
    .build();
```

## Which settings can I use

The tables below cover all settings recognized by the nJAMS SDK itself. Settings are passed to the SDK through a
`ClientSettings` instance (see the section above) as plain key/value pairs. Each key is defined as a constant in
`NjamsSettings`.

<details>
<summary>All current settings with their default values</summary>

```properties
njams.sdk.configuration.file.file=configuration.json
njams.sdk.configuration.provider=file

njams.sdk.bootstrap.recording=true
njams.sdk.disable.secure.processing=false
njams.sdk.discardpolicy=discard
njams.sdk.flush_interval=30
njams.sdk.flushsize=5242880
njams.sdk.logAllErrors=false
njams.sdk.logLevel.default=INFO
njams.sdk.logMode.default=COMPLETE
njams.sdk.maxqueuelength=8
njams.sdk.maxsenderthreads=8
njams.sdk.minsenderthreads=1
njams.sdk.payload.limit.applyToStartData=false
njams.sdk.payload.limit.mode=none
njams.sdk.payload.limit.size=
njams.sdk.process.exclude.regex.<name>=
njams.sdk.senderthreadidletime=10000
njams.sdk.truncateActivitiesLimit=0
njams.sdk.truncateOnSuccess=false

njams.sdk.communication=
njams.sdk.communication.connect.timeout=30000
njams.sdk.communication.containerMode=true
njams.sdk.communication.maxMessageSize=0
njams.sdk.communication.shared=false
njams.sdk.communication.startup.failbehavior=fail
njams.sdk.communication.type=

njams.sdk.communication.http.base.url=
njams.sdk.communication.http.compression.enabled=false
njams.sdk.communication.http.dataprovider.suffix=
njams.sdk.communication.http.password=
njams.sdk.communication.http.proxy.host=
njams.sdk.communication.http.proxy.password=
njams.sdk.communication.http.proxy.port=80
njams.sdk.communication.http.proxy.user=
njams.sdk.communication.http.ssl.certificate.file=
njams.sdk.communication.http.ssl.keyStore=
njams.sdk.communication.http.ssl.keyStorePassword=
njams.sdk.communication.http.ssl.keyStoreType=jks
njams.sdk.communication.http.ssl.trustStore=
njams.sdk.communication.http.ssl.trustStorePassword=
njams.sdk.communication.http.ssl.trustStoreType=jks
njams.sdk.communication.http.ssl.unsafe.disableHostnameVerification=false
njams.sdk.communication.http.ssl.unsafe.trustAllCertificates=false
njams.sdk.communication.http.user=

njams.sdk.communication.jms.connectionFactory=
njams.sdk.communication.jms.delivery.mode=PERSISTENT
njams.sdk.communication.jms.destination=njams
njams.sdk.communication.jms.destination.commands=
njams.sdk.communication.jms.destination.prefix=njams
njams.sdk.communication.jms.java.naming.factory.initial=
njams.sdk.communication.jms.java.naming.provider.url=
njams.sdk.communication.jms.java.naming.security.credentials=
njams.sdk.communication.jms.java.naming.security.principal=
njams.sdk.communication.jms.javax.net.ssl.keyStore=
njams.sdk.communication.jms.javax.net.ssl.keyStorePassword=
njams.sdk.communication.jms.javax.net.ssl.keyStoreType=
njams.sdk.communication.jms.javax.net.ssl.trustStore=
njams.sdk.communication.jms.javax.net.ssl.trustStorePassword=
njams.sdk.communication.jms.javax.net.ssl.trustStoreType=
njams.sdk.communication.jms.jmsFactory=
njams.sdk.communication.jms.password=
njams.sdk.communication.jms.supportsMessageSelector=true
njams.sdk.communication.jms.username=

njams.sdk.communication.kafka.admin.<kafka-setting>=
njams.sdk.communication.kafka.client.<kafka-setting>=
njams.sdk.communication.kafka.client.bootstrap.servers=
njams.sdk.communication.kafka.consumer.<kafka-setting>=
njams.sdk.communication.kafka.producer.<kafka-setting>=
njams.sdk.communication.kafka.replyProducerIdleTime=30000
njams.sdk.communication.kafka.topicPrefix=njams

njams.sdk.subagent.enabled=true
njams.sdk.subagent.host=localhost
njams.sdk.subagent.port=6450

njams.sdk.datamasking.enabled=true
njams.sdk.datamasking.regex.<name>=

njams.sdk.debug.messagedir=
```

</details>

> **Note:** nJAMS client implementations built on top of this SDK may define additional settings of their own. Consult
> the documentation of the specific client for those.

### Configuration

| Property                           | Default | Description                                                                                                                                  | Tags |
|------------------------------------|---------|----------------------------------------------------------------------------------------------------------------------------------------------|------|
| `njams.sdk.configuration.file.file` | `configuration.json` | Path of the file the `file` configuration provider persists the runtime configuration to. A relative path is resolved against the working directory. |      |
| `njams.sdk.configuration.provider` | `file`  | Selects the configuration provider used for persisting runtime settings such as tracepoints and data-masking rules. Values: `file`, `memory` |      |

### General SDK Settings

| Property                                         | Default    | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      | Tags                                                                                                                                                                                                                                                                                 |
|--------------------------------------------------|------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `njams.client.sdk.discardpolicy`                 | `none`     | Replaced by `njams.sdk.discardpolicy`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                           | <kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd>                                                                                            |
| `njams.client.sdk.disable.secure.processing`     | `false`    | Replaced by `njams.sdk.disable.secure.processing`.                                                                                                                                                                                                                                                                                                                                                                                                                                                               | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.client.sdk.disable.startdata`             | `false`    | Replaced by `njams.sdk.disable.startdata`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                       | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.3</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.client.sdk.flush_interval`                | `30`       | Replaced by `njams.sdk.flush_interval`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                          | <kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd>                                                                                            |
| `njams.client.sdk.flushsize`                     | `5242880`  | Replaced by `njams.sdk.flushsize`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                               | <kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd>                                                                                            |
| `njams.client.sdk.maxqueuelength`                | `8`        | Replaced by `njams.sdk.maxqueuelength`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                          | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.client.sdk.maxsenderthreads`              | `8`        | Replaced by `njams.sdk.maxsenderthreads`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                        | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.client.sdk.minsenderthreads`              | `1`        | Replaced by `njams.sdk.minsenderthreads`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                        | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.client.sdk.senderthreadidletime`          | `10000`    | Replaced by `njams.sdk.senderthreadidletime`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                    | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.0.4</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.sdk.bootstrap.recording`                  | `true`     | Initial default for client-wide start-data recording. Applied only once when a fresh client configuration is created. Set to `false` to start with recording disabled.                                                                                                                                                                                                                                                                                                                                           | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.disable.secure.processing`            | `false`    | When `true`, disables the XML secure-processing feature (`XMLConstants.FEATURE_SECURE_PROCESSING`). Useful when the environment contains an old XML library that does not support this feature.                                                                                                                                                                                                                                                                                                                  | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.disable.startdata`                    | `false`    | When `true`, globally disables collecting job start-data. Also disables replay functionality. Use `njams.sdk.bootstrap.recording` instead. Recording is now fully server-driven.                                                                                                                                                                                                                                                                                                                                 | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.sdk.discardpolicy`                        | `discard`  | What to do with a message that cannot be sent immediately (a momentarily full destination or a broken connection). Values: `none`, `onconnectionloss`, `discard`. Behaves identically across all transports (HTTP, JMS, Kafka) — see [What does njams.sdk.discardpolicy control](#what-does-njamssdkdiscardpolicy-control). **⚠ Default changed from `none` to `discard` in 6.0.0.** Clients upgrading from earlier versions will now discard undeliverable messages instead of blocking; set to `none` explicitly to restore the previous blocking behavior.                                                                                                                                     | <kbd style="background-color:#e36209;color:#fff;border-color:#e36209">changed 6.0.0</kbd>                                                                                                                                                                                            |
| `njams.sdk.flush_interval`                       | `30`       | Flush interval in seconds. The current log message is flushed if no message has been sent within this interval. See [How does the SDK control sending messages to nJAMS Server](#how-does-the-sdk-control-sending-messages-to-njams-server).                                                                                                                                                                                                                                                                   |                                                                                                                                                                                                                                                                                      |
| `njams.sdk.flushsize`                            | `5242880`  | Minimum size of a log message before it is flushed. The message is flushed when the estimated size exceeds this threshold. The size estimate accounts for every activity's base size, event messages, event codes and attributes, in addition to payloads, stack traces and start data. See [How does the SDK control sending messages to nJAMS Server](#how-does-the-sdk-control-sending-messages-to-njams-server).                                                                                            |                                                                                                                                                                                                                                                                                      |
| `njams.sdk.logAllErrors`                         | `false`    | When `true`, error events are created for both unhandled and handled errors. By default, error events are only created for errors not handled by the execution engine.                                                                                                                                                                                                                                                                                                                                           | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.0.12</kbd>                                                                                                                                                                                             |
| `njams.sdk.logLevel.default`                     | `INFO`     | Default log level applied to processes until a process-specific configuration overrides it. Values: `INFO`, `SUCCESS`, `WARNING`, `ERROR`                                                                                                                                                                                                                                                                                                                                                                        | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.logMode.default`                      | `COMPLETE` | Default log mode applied to the client until a configuration-specific value is set. Values: `COMPLETE`, `EXCLUSIVE`, `NONE`                                                                                                                                                                                                                                                                                                                                                                                      | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.maxqueuelength`                       | `8`        | Maximum number of messages held in the internal send queue before processing blocks or messages are discarded (according to `njams.sdk.discardpolicy`).                                                                                                                                                                                                                                                                                                                                                          |                                                                                                                                                                                                                                                                                      |
| `njams.sdk.maxsenderthreads`                     | `8`        | Maximum number of sender threads. New threads are started when the queue has pending messages and the current thread count is below this limit.                                                                                                                                                                                                                                                                                                                                                                  |                                                                                                                                                                                                                                                                                      |
| `njams.sdk.minsenderthreads`                     | `1`        | Minimum (core) number of sender threads. Core threads are not removed even when idle.                                                                                                                                                                                                                                                                                                                                                                                                                            |                                                                                                                                                                                                                                                                                      |
| `njams.sdk.payload.limit.applyToStartData`       | `false`    | When `true`, the payload limit (`njams.sdk.payload.limit.mode` / `njams.sdk.payload.limit.size`) is also applied to a job's **start data**. Start data that is truncated or discarded this way makes that job **non-replayable** (`$njams_recorded` is cleared); start data that fits the limit keeps the job replayable. Default `false` leaves start data unlimited. Note: to actually bound memory while serializing very large start data, register a payload-size-honouring serializer (e.g. the JSON serializer) for the start-data type — the default `toString`-based serializer builds the full representation first, so this option then only bounds the transmitted/stored size. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd> |
| `njams.sdk.payload.limit.mode`                   | `none`     | Limits the size of large payload fields (trace input/output, event payload, event stack trace, attribute values). Values: `truncate` (cut at limit), `discard` (remove entirely), `none` (no limit). Requires `njams.sdk.payload.limit.size` when set to `truncate` or `discard`.                                                                                                                                                                                                                                | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.payload.limit.size`                   | —          | Maximum payload size in characters. Required when `njams.sdk.payload.limit.mode` is `truncate` or `discard`.                                                                                                                                                                                                                                                                                                                                                                                                     | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.process.exclude.regex.<name>`         | —          | Excludes processes whose path matches the given Java regular expression. Append any name after the prefix to define multiple patterns. Matching is a full match against the canonical process path (e.g. `>MyApp>MyProcess>`) and is case-sensitive — prefix with `(?i)` for case-insensitive matching. Applied **in addition** to the process filters configured via the nJAMS server: a process is excluded if it is excluded by either mechanism. An explicit include filter takes precedence and re-includes it. Invalid expressions are ignored. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.senderthreadidletime`                 | `10000`    | Time in milliseconds after which an idle non-core sender thread is removed.                                                                                                                                                                                                                                                                                                                                                                                                                                      |                                                                                                                                                                                                                                                                                      |
| `njams.sdk.server.compatibility`                 | —          | Server version compatibility switch. Set to the version of the nJAMS server you are running against (e.g., `6.1`) to restore SDK behaviors that were changed in 6.0 but are not yet supported by that server version. Leave unset for current SDK behavior. **Effects when set to `6.1`:** transitions created without an explicit name carry the transition ID as their name (required for nJAMS server versions that do not yet support nameless transitions). Remove this setting once the server is updated. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 6.0.0</kbd>                                                                                              |
| `njams.sdk.truncateActivitiesLimit`              | `0`        | When set to a positive number, the client stops sending detailed activity and transition data once this many activities have been recorded in a job. Job status and event data continue to be sent. The smaller of client and server settings takes effect. Requires nJAMS server 5.1 or later.                                                                                                                                                                                                                  | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.truncateOnSuccess`                    | `false`    | When `true`, detailed activity and transition data is omitted for jobs that complete successfully. Job status and event data are still sent. Only affects the last message of a multi-message job. Requires nJAMS server 5.1 or later.                                                                                                                                                                                                                                                                           | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd>                                                                                                                                                                                              |
| `njams.client.sdk.deprecatedsubprocesspathfield` | `false`    | Must be `true` when sending data to nJAMS server older than 5.1.0. Remove or set to `false` when using server 5.1.0 or later.                                                                                                                                                                                                                                                                                                                                                                                    | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 5.0.0</kbd>                                                                                                 |
| `njams.client.sdk.minqueuelength`                | `1`        | Replaced by `njams.client.sdk.minsenderthreads`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.0.4</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 4.1.0</kbd>                                                                                                 |

### Communication

| Property                                  | Default | Description                                                                                                                                                                                                                                                                                                                                                                                            | Tags                                                                                                                                                                                    |
|-------------------------------------------|---------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `njams.client.sdk.sharedcommunications`   | `false` | Replaced by `njams.sdk.communication.shared`.                                                                                                                                                                                                                                                                                                                                                          | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.3</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.sdk.communication`                 | —       | Selects the communication transport. Values: `HTTP`, `JMS`, `KAFKA`, or a custom implementation name. `njams.sdk.communication.type` is an equally valid alternative key (see below); neither is deprecated.                                                                                                                                                                                          |                                                                                                                                                                                         |
| `njams.sdk.communication.type`            | —       | Equally valid alternative to `njams.sdk.communication`. `njams.sdk.communication` is also the prefix of every transport-specific setting (e.g. `njams.sdk.communication.http.base.url`), so it cannot be expressed in a hierarchical configuration format such as YAML, where a key is either a scalar or a parent of nested keys, never both. Use this key instead in such sources.                | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd>                                                                                                 |
| `njams.sdk.communication.connect.timeout` | `30000` | Maximum time in milliseconds the SDK waits for the *sender's* initial communication connection during `Njams.start()`. What happens on timeout depends on `njams.sdk.communication.startup.failbehavior`: under the default `fail` policy (or `exit`), `start()` returns `false` and the SDK instance stays inactive; under `reconnect`, `start()` returns `true` instead and the connection is retried in the background. Applies to all transports. The receiver's own connection is independent of this timeout — see [What happens when the communication backend is unreachable at startup](#what-happens-when-the-communication-backend-is-unreachable-at-startup).                                 | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd>                                                                                                 |
| `njams.sdk.communication.containerMode`   | `true`  | Enables container/cluster mode. When `true`, the SDK generates a unique client ID per instance so that targeted commands (e.g. replay) are routed to the correct node in a load-balanced setup. Disable only in confirmed single-node deployments.                                                                                                                                                     | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                 |
| `njams.sdk.communication.maxMessageSize`  | `0`     | Maximum message body size in bytes. Messages exceeding this size are split into chunks before sending. A value of `0` or less disables splitting. The minimum allowed value is 10240 bytes. For Kafka, the smaller of this value and the Kafka producer's `max.request.size` is used. Requires nJAMS server 6.1.2 or later for transports other than Kafka.                                            | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.3</kbd>                                                                                                 |
| `njams.sdk.communication.shared`          | `false` | When `true`, the sender thread pool is shared across all `Njams` instances in the same JVM, and — for JMS and Kafka — a single receiver is shared as well. HTTP always uses a dedicated receiver per instance, since there are no connection limits to save by sharing. By default each instance has its own dedicated sender pool and receiver. Has no effect when only one `Njams` instance is used. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                 |
| `njams.sdk.communication.startup.failbehavior` | `fail` | Controls how `Njams.start()` reacts when SDK startup fails — including, but not limited to, the *sender's* initial transport connect attempt not succeeding within `njams.sdk.communication.connect.timeout`. `fail` (default): `start()` returns `false` and the SDK instance stays inactive, leaving it to the client to decide whether to continue without nJAMS. `exit`: behaves exactly like `fail` within the SDK; only `Njams.startup()` reports `EXIT` instead of `FAIL`. Differentiating the two (terminate the runtime instead of only withdrawing the client) has to be implemented by the client, otherwise `fail` and `exit` are treated fully equal depending on the client's implementation; see the respective client's documentation for how it reacts. `reconnect`: if the *initial connect attempt* fails, `start()` returns `true` and the connection is retried in the background until it succeeds; unlike `fail`/`exit`, this covers the initial connect attempt only — any other startup failure still fails startup. Governs the **sender only** — the receiver's connection outcome never affects `start()`'s return value, at startup or later; it always retries in the background unconditionally. See [What happens when the communication backend is unreachable at startup](#what-happens-when-the-communication-backend-is-unreachable-at-startup). | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.1.0</kbd> |

### HTTP / HTTPS

Set `njams.sdk.communication=HTTP`. HTTPS is used automatically when the base URL uses the `https` scheme; the separate
`HTTPS` communication value is deprecated since 5.0.0.

```properties
# Minimum settings to get started
njams.sdk.communication=HTTP
njams.sdk.communication.http.base.url=http://localhost:8080/njams/
njams.sdk.communication.http.dataprovider.suffix=sdk
```

`njams.sdk.communication.http.user`/`.password` are additionally required only if the nJAMS server enforces
authentication (supported since nJAMS server 6.0.1). With credentials configured, the SDK holds one server session
instead of authenticating every request.

| Property                                                              | Default | Description                                                                                                                                                                             | Tags                                                                                                                                                                                                                                                                                 |
|-----------------------------------------------------------------------|---------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `njams.sdk.communication.http.base.url`                               | —       | Base URL of the nJAMS server (e.g. `http://localhost:8080/njams/`).                                                                                                                     | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.compression.enabled`                    | `false` | When `true`, HTTP request bodies are compressed with GZIP. Requires nJAMS server support.                                                                                               | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.3</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.connection.test`                        | —       | Set to `legacy` to skip the initial connection test and use the legacy fallback immediately. Only needed for nJAMS server versions older than 5.3.4. Auto-detection is now always used. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd><br><kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd> |
| `njams.sdk.communication.http.dataprovider.suffix`                    | —       | Path suffix of the nJAMS dataprovider to send events to (e.g. `dp1`).                                                                                                                   | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.password`                               | —       | Password for nJAMS server authentication. The account must have the `ingest-service` system privilege.                                                                                  | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.proxy.host`                             | —       | Proxy host name or IP address.                                                                                                                                                          | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.proxy.password`                         | —       | Password for proxy authentication.                                                                                                                                                      | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.proxy.port`                             | `80`    | Proxy port.                                                                                                                                                                             | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.proxy.user`                             | —       | User name for proxy authentication.                                                                                                                                                     | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.certificate.file`                   | —       | Full path to a PEM certificate file for SSL.                                                                                                                                            |                                                                                                                                                                                                                                                                                      |
| `njams.sdk.communication.http.ssl.keyStore`                           | —       | Full path to a keystore file for SSL.                                                                                                                                                   | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.keyStorePassword`                   | —       | Password for the keystore.                                                                                                                                                              | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.keyStoreType`                       | `jks`   | Keystore format.                                                                                                                                                                        | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.trustStore`                         | —       | Full path to a truststore file for SSL certificate verification.                                                                                                                        | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.trustStorePassword`                 | —       | Password for the truststore.                                                                                                                                                            | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.trustStoreType`                     | `jks`   | Truststore format.                                                                                                                                                                      | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.unsafe.disableHostnameVerification` | `false` | When `true`, host name verification is skipped during SSL handshake. **Reduces security — use only in controlled environments.**                                                        | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.ssl.unsafe.trustAllCertificates`        | `false` | When `true`, all SSL certificates are accepted without validation. **Reduces security — use only in controlled environments.**                                                          | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.user`                                   | —       | User name for nJAMS server authentication. The account must have the `ingest-service` system privilege.                                                                                 | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.0</kbd>                                                                                                                                                                                              |
| `njams.sdk.communication.http.dataprovider.prefix`                    | —       | Replaced by `njams.sdk.communication.http.dataprovider.suffix`.                                                                                                                         | <kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 5.0.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 6.0.0</kbd>                                                                                            |

### JMS

Set `njams.sdk.communication=JMS`.

Both JMS API namespaces are supported: `javax.jms` and `jakarta.jms`. The SDK uses whichever of the two your
application provides. There is nothing to configure for this, and all settings below apply either way.

```properties
# Minimum settings to get started (standard JNDI lookup, e.g. ActiveMQ Classic)
njams.sdk.communication=JMS
njams.sdk.communication.jms.java.naming.factory.initial=org.apache.activemq.jndi.ActiveMQInitialContextFactory
njams.sdk.communication.jms.java.naming.provider.url=tcp://localhost:61616
njams.sdk.communication.jms.connectionFactory=QueueConnectionFactory
njams.sdk.communication.jms.destination=njams
```

`njams.sdk.communication.jms.username`/`.password` (and JNDI `java.naming.security.principal`/`.credentials`) are
additionally required only if the broker/JNDI provider enforces authentication.

| Property                                                       | Default      | Description                                                                                                                                                                                                                         | Tags                                                                                    |
|----------------------------------------------------------------|--------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------|
| `njams.sdk.communication.jms.connectionFactory`                | —            | Name used to look up the JMS `ConnectionFactory`. As of 5.0.3, also used for a two-step `JmsFactory` SPI lookup before falling back to JNDI.                                                                                        |                                                                                         |
| `njams.sdk.communication.jms.delivery.mode`                    | `PERSISTENT` | JMS delivery mode for outbound messages. Values: `PERSISTENT`, `NON_PERSISTENT` / `NONPERSISTENT`, `RELIABLE` (Tibco EMS only, since 5.0.3). **Note:** Non-persistent mode can lead to message loss and inconsistent data in nJAMS. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd> |
| `njams.sdk.communication.jms.destination`                      | `njams`      | Common prefix for the event, command, and error queues / topics (e.g. `njams`). `njams.sdk.communication.jms.destination.prefix` is an equally valid alternative key (see below); neither is deprecated.                            |                                                                                         |
| `njams.sdk.communication.jms.destination.prefix`               | `njams`      | Equally valid alternative to `njams.sdk.communication.jms.destination`, which is also the prefix of `njams.sdk.communication.jms.destination.commands` and therefore cannot be expressed in a hierarchical configuration format such as YAML. Use this key instead in such sources.                                                | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd> |
| `njams.sdk.communication.jms.destination.commands`             | —            | Overrides the commands topic name when it does not follow the default convention (`<destination>.commands`).                                                                                                                        |                                                                                         |
| `njams.sdk.communication.jms.java.naming.factory.initial`      | —            | JNDI initial context factory class (e.g. `org.apache.activemq.jndi.ActiveMQInitialContextFactory`).                                                                                                                                    |                                                                                         |
| `njams.sdk.communication.jms.java.naming.provider.url`         | —            | JNDI provider URL (e.g. `tcp://localhost:61616`).                                                                                                                                                                           |                                                                                         |
| `njams.sdk.communication.jms.java.naming.security.credentials` | —            | JNDI password.                                                                                                                                                                                                                      |                                                                                         |
| `njams.sdk.communication.jms.java.naming.security.principal`   | —            | JNDI user name.                                                                                                                                                                                                                     |                                                                                         |
| `njams.sdk.communication.jms.javax.net.ssl.keyStore`           | —            | Path to the JMS SSL keystore.                                                                                                                                                                                                       |                                                                                         |
| `njams.sdk.communication.jms.javax.net.ssl.keyStorePassword`   | —            | Password for the JMS SSL keystore.                                                                                                                                                                                                  |                                                                                         |
| `njams.sdk.communication.jms.javax.net.ssl.keyStoreType`       | —            | Type of the JMS SSL keystore (e.g. `jks`).                                                                                                                                                                                          |                                                                                         |
| `njams.sdk.communication.jms.javax.net.ssl.trustStore`         | —            | Path to the JMS SSL truststore.                                                                                                                                                                                                     |                                                                                         |
| `njams.sdk.communication.jms.javax.net.ssl.trustStorePassword` | —            | Password for the JMS SSL truststore.                                                                                                                                                                                                |                                                                                         |
| `njams.sdk.communication.jms.javax.net.ssl.trustStoreType`     | —            | Type of the JMS SSL truststore (e.g. `jks`).                                                                                                                                                                                        |                                                                                         |
| `njams.sdk.communication.jms.jmsFactory`                       | —            | Explicitly selects a `JmsFactory` SPI implementation by name. Only needed when the desired `JmsFactory` also uses the `connectionFactory` key internally (e.g. a custom JNDI variant), making disambiguation necessary.             | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.3</kbd> |
| `njams.sdk.communication.jms.password`                         | —            | JMS connection password.                                                                                                                                                                                                            |                                                                                         |
| `njams.sdk.communication.jms.supportsMessageSelector`          | `true`       | When `false`, the JMS implementation does not support message selectors. The SDK then uses a workaround that requires an additional queue with the `.project` suffix.                                                               | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 5.0.3</kbd> |
| `njams.sdk.communication.jms.username`                         | —            | JMS connection user name.                                                                                                                                                                                                           |                                                                                         |

### Kafka

Set `njams.sdk.communication=KAFKA`.

| Property                                                 | Default | Description                                                                                                                                                                                             | Tags                                                                                                                                                                                 |
|----------------------------------------------------------|---------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `njams.sdk.communication.kafka.admin.*`                  | —       | Properties passed directly to the Kafka admin client.                                                                                                                                                   | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                              |
| `njams.sdk.communication.kafka.client.*`                 | —       | Properties passed to all Kafka client types (consumer, producer, and admin). Acts as a shortcut for setting a property on all three at once.                                                            | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                              |
| `njams.sdk.communication.kafka.client.bootstrap.servers` | —       | **Required.** Comma-separated list of Kafka bootstrap servers (e.g. `host1:9092,host2:9092`).                                                                                                           | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                              |
| `njams.sdk.communication.kafka.consumer.*`               | —       | Properties passed directly to the Kafka consumer client.                                                                                                                                                | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                              |
| `njams.sdk.communication.kafka.producer.*`               | —       | Properties passed directly to the Kafka producer client.                                                                                                                                                | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                              |
| `njams.sdk.communication.kafka.replyProducerIdleTime`    | `30000` | Time in milliseconds after which an idle reply producer is closed.                                                                                                                                      | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                              |
| `njams.sdk.communication.kafka.topicPrefix`              | `njams` | Prefix for the event, project, commands, and optional error topics. The topics must exist in the Kafka cluster.                                                                                         | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd>                                                                                              |
| `njams.sdk.communication.kafka.commandsTopic`            | —       | Overrode the commands topic name. Replaced by the standard topic naming convention based on `topicPrefix`.                                                                                              | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.0</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 5.0.0</kbd> |
| `njams.sdk.communication.kafka.largeMessageMode`         | —       | Controlled how messages larger than the Kafka limit were handled (`split` or `discard`). Splitting is now the standard behavior; `discard` was a compatibility option for nJAMS server 5.2.0 and 5.2.1. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.2.2</kbd><br><kbd style="background-color:#24292f;color:#fff;border-color:#24292f">removed 5.0.0</kbd> |

### Argos / Metrics

| Property                     | Default     | Description                                                                                             | Tags                                                                                    |
|------------------------------|-------------|---------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------|
| `njams.sdk.subagent.enabled` | `true`      | Enables the Argos subagent component. Has no effect if the client does not implement the Argos feature. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd> |
| `njams.sdk.subagent.host`    | `localhost` | Host name or IP address of the nJAMS Agent instance to send Argos metrics to.                           | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd> |
| `njams.sdk.subagent.port`    | `6450`      | Port of the nJAMS Agent instance.                                                                       | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.1.0</kbd> |

### Data Masking

| Property                             | Default | Description                                                                                                                                                                                                                                                | Tags                                                                                     |
|--------------------------------------|---------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------|
| `njams.sdk.datamasking.enabled`      | `true`  | Enables data masking. When `false`, masking is disabled for all regex rules defined in both settings and `configuration.json`.                                                                                                                             | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.0.16</kbd> |
| `njams.sdk.datamasking.regex.<name>` | —       | Defines a data-masking regex rule. `<name>` is an arbitrary label; the value is a Java regex pattern (`java.util.regex.Pattern`). Multiple rules can be defined with different names. Example: `njams.sdk.datamasking.regex.maskPasswords=password:\s*\S+` | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.0.16</kbd> |

### Debug

The settings below are debug only — intended for development and troubleshooting, not for production use.

| Property                      | Default | Description                                                                                                                                                                                                                                       | Tags                                                                                      |
|--------------------------------|---------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------|
| `njams.sdk.debug.messagedir`  | —       | Directory path for debug message dumps. When set, each outbound message is written as an individual `.json` file to a per-run subdirectory (`yyyyMMdd-HHmmss`) under this path. Each file contains the message's logical headers and JSON body. When not set the feature is completely inactive. | <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd> |

## How does the SDK control sending messages to nJAMS Server

nJAMS server, respectively Elasticsearch, is not very good at handling high-frequency updates to the
same job/`logId`, even though it handles a high volume of log messages for different jobs in parallel
without issue. Because of this, the SDK — not the client application — decides when a job's log message
is actually sent:

- **Project messages** are sent once when `Njams` is started, plus any additional incremental project
  messages a client explicitly sends for supplemental resources. The nJAMS server can also request a
  resend; the SDK responds with the current, full merged project message.
- **Log messages** are identified by `logId` — one per job (process execution). Sending a second message
  with the same `logId` updates that job's message on the server rather than creating a new one.
- For a typical short-running job, the SDK sends **exactly one** log message, at job end.
- For a long-running or large job, the SDK sends an **intermediate** log message only when the job's
  accumulated data exceeds `njams.sdk.flushsize` or has not been flushed within
  `njams.sdk.flush_interval` (see [General SDK Settings](#general-sdk-settings)) — never on a fixed
  schedule regardless of size.
- There is intentionally **no supported way for a client application to force an additional flush.**
  The `JobImpl.flush()`/`JobImpl.timerFlush(...)` methods (not part of the `Job` interface) are no longer public
  (SDK-internal only, since 6.1.0);
  obtaining a sender/transport instance directly and sending messages yourself is also
  unsupported and bypasses these safeguards — doing so can overwhelm nJAMS server, respectively
  Elasticsearch, with updates to the same `logId` and lead to processing delays or message loss.

## What does njams.sdk.discardpolicy control

When a send attempt does not succeed immediately — the destination is momentarily full, or the connection is
broken — `njams.sdk.discardpolicy` decides what happens to the message. All three built-in transports (HTTP, JMS,
Kafka) apply the same policy identically; the retry/discard handling is centralized in the SDK rather than
implemented separately per transport.

- `none`: never discards for a transport-level problem. A momentarily full destination is waited out on the same
  connection; a broken connection is retried until it comes back. The one exception is a message the target
  rejects permanently (for HTTP, a `413` over the server's payload limit) — retrying cannot help, so it is
  dropped regardless of the policy.
- `onconnectionloss`: waits out a momentarily full destination exactly like `none`, and discards a message only
  once the failure is confirmed to be a connection problem rather than transient backpressure. That confirmation
  is always reported, so the SDK reconnects and any registered `SenderRecoveryListener` is notified.
- `discard` (default since 6.0.0): never delays the monitored application. A send that does not succeed
  immediately is given up on at once and the message is dropped, whether the underlying cause is a full
  destination or a broken connection.

See [What happens when the communication backend is unreachable at startup](#what-happens-when-the-communication-backend-is-unreachable-at-startup)
for how this policy applies to messages produced while the initial connection is still being established.

## What happens when the communication backend is unreachable at startup

`Njams.start()`'s success depends only on the **sender**. It does not block indefinitely when the sender's
communication backend cannot be reached: the maximum wait is bounded by the
[`njams.sdk.communication.connect.timeout`](#communication) setting (default `30000` ms). What happens once that
time elapses without a successful sender connection is controlled by
[`njams.sdk.communication.startup.failbehavior`](#communication):

- `fail` (default): `start()` logs an error and returns `false`. The SDK instance is then completely inactive,
  and no sender reconnect thread is started. It is the client application's responsibility to check the return
  value of `start()`, log the failure, and withdraw the client completely so that it does not interfere with the
  runtime. Do not create jobs on this instance; they fail with an exception. The SDK has already released
  everything the failed `start()` acquired, so no cleanup is needed. Calling `start()` again later is possible
  and performs a new startup attempt.
- `exit`: behaves exactly like `fail` within the SDK. The only difference is the outcome reported by
  `Njams.startup()` (see below). This has to be implemented by the client; otherwise `fail` and `exit` are treated
  fully equal. See the respective client's documentation for how it reacts.
- `reconnect`: `start()` returns `true` and the sender connection is retried in the background until it succeeds.
  The SDK instance is considered started; messages produced before the connection is established are subject to
  the configured [discard policy](#what-does-njamssdkdiscardpolicy-control) (`njams.sdk.discardpolicy`), which by
  default discards them while disconnected. This includes the initial project message sent right after
  `start()`: if the discard policy drops it while the connection is still being established, it is treated like
  any other discarded message, and the nJAMS server requests a resend if it misses it.

`fail` and `exit` apply to every way SDK startup can fail, not only an unreachable backend — for example the
configured transport cannot be instantiated, or the initial project message cannot be built. `reconnect` applies to
the initial connect attempt only; any other startup failure has nothing to retry and still fails startup, reporting
`FAIL`.

**`Njams.startup()`** does the same as `start()` but returns a `StartupResult` (since 6.1.0), for clients that want
to differentiate `fail` from `exit`. It is not needed otherwise; `start()` keeps working as before and returns
`true` only for `CONTINUE`. The result tells the client how to react:

- `CONTINUE`: continue normal startup.
- `FAIL`: the runtime continues without the client, i.e., the client withdraws itself from the runtime as far as
  possible.
- `EXIT`: terminate the runtime. Returned instead of `FAIL` — for any startup failure — if the startup fail-behavior is `exit`.

The SDK itself treats `FAIL` and `EXIT` identically (the instance stays inactive). Reacting differently has to be
implemented by the client; see the respective client's documentation for how it reacts.

This applies to all transports (HTTP, JMS, Kafka). For JMS in particular, the JMS API provides no standard
connection timeout; without this bound a startup attempt against an unreachable broker could silently block for
60–120 seconds at the OS TCP level.

**The receiver is independent and never blocks or fails startup** (its ongoing connection is a different
matter — see below). Unlike the sender, the receiver's connection
outcome — whether at startup or later — never affects `start()`'s return value, and is not governed by
`njams.sdk.communication.startup.failbehavior` or any other setting: it always retries in the background
unconditionally. This is intentional — if the receiver cannot connect, the client can still push monitoring data
to nJAMS normally; it can only not receive commands from the server, which is a rare occurrence. On a receiver
connection loss the SDK logs a warning (`Receiver connection lost or not established. The client will not receive any commands from
the server until connected.`, including the cause once per outage) and an info once it reconnects (`Receiver reconnected. Handling server commands
resumed.`).

The receiver's connection is also re-verified when the *sender* group recovers from a connection outage. A
receiver spends nearly all of its time passively waiting for commands, so it can miss a connection loss entirely;
when the sender group reconnects after an outage in which its own connect attempts actually failed, the receiver
cycles its connection once to re-establish it. This does not happen for a send failure against a reachable
endpoint (a load peak, a throttled or briefly failing target), so a healthy receiver is not disturbed by ordinary
send retries. <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 6.0.0</kbd>

```java
Njams njams = new Njams(path, version, category, settings);
// connection attempt starts in background automatically
// ... register process models, add collectors, etc. ...
boolean started = njams.start(); // awaits connection; may return immediately if already done
if(!started){
    // connection could not be established within the timeout — log it and withdraw the client
}
```

**Overlap with application setup.** The SDK starts both connection attempts in the background automatically when
the `Njams` instance is constructed. When `start()` is subsequently called, it awaits only the sender's
already-running connection, applying the timeout to the remaining wait.

## How to modify the process model view (SVG)

nJAMS renders each process as an SVG diagram shown in the server UI. Producing that diagram is split into two
independent steps:

1. **Layout** — a `ProcessModelLayouter` assigns x/y coordinates and dimensions to every `ActivityModel`.
2. **Rendering** — a `ProcessDiagramFactory` converts the laid-out `ProcessModel` into SVG markup.

Both can be customized independently on the `Njams` instance.

> **Reproducible SVG.** The nJAMS server detects when a process's SVG is unchanged and skips storing it
> redundantly. For this to work, repeated builds of the same, unchanged process must produce an **identical**
> SVG — diagram generation must be deterministic. Anything that injects run-to-run variation into the markup
> defeats it: a common pitfall is embedding randomly generated element ids, which makes every build's SVG
> differ and forces the server to store a fresh copy each time. Keep the inputs to diagram generation stable
> and deterministic — see [Activity IDs](Activity-IDs) for choosing stable activity ids.

### Layout

The default layouter since 6.0 is `CommonBfsModelLayouter`. It performs a two-pass algorithm — a bottom-up sizing pass
that computes group dimensions from their contents, followed by a top-down placement pass using per-column widths — and
correctly handles parallel branches, convergence nodes, and nested groups. For a detailed description of the algorithm
and its known limitations, see [CommonBfsModelLayouter Algorithm](CommonBfsModelLayouter-Algorithm).

`SimpleProcessModelLayouter`, the previous default, is deprecated. It does not correctly handle parallel branches,
multiple start activities, or groups with more than one start activity. If you relied on the default, no code change
is needed — `CommonBfsModelLayouter` is now used automatically. However, your model may look different due to the
improved layout.

**Custom layouter** — the standard way to control layout is to implement
`com.im.njams.sdk.model.layout.ProcessModelLayouter`. The interface has a single method:

```java
public class MyLayouter implements ProcessModelLayouter {
    @Override
    public void layout(ProcessModel processModel) {
        // set x, y, width, height on each ActivityModel and GroupModel
    }
}
```

Register it on the `Njams` instance before starting (since 6.0.0 via the `model()` facet; the former
`njams.setProcessModelLayouter(...)` was removed in 6.1.0):

```java
njams.model().setLayouter(new MyLayouter());
```

If the `ActivityModel` elements in your process model are already populated with coordinates and dimensions — for
example, when coordinates are imported from an external source — use `NoopLayouter` instead to skip the layout step
entirely:

```java
njams.model().setLayouter(new NoopLayouter());
```

### Modifying the SVG output

The built-in `NjamsProcessDiagramFactory` generates SVG that meets the structural and formatting requirements of the
nJAMS server. **Replacing it with a completely custom `ProcessDiagramFactory` implementation is not recommended** — the
server relies on specific SVG conventions that `NjamsProcessDiagramFactory` encodes. Instead, extend or configure the
existing factory.

**XSLT post-processing** — supply an XSLT stylesheet to be applied to the SVG DOM just before it is serialized to a
string. Use this to restyle, reorder, or augment the generated SVG without touching the drawing logic:

```java
NjamsProcessDiagramFactory factory = new NjamsProcessDiagramFactory(njams)
    .withXslt(MyClass.class.getResourceAsStream("/my-svg-transform.xsl"));
njams.model().setDiagramFactory(factory);
```

Three `withXslt()` overloads are available: `withXslt(Source)`, `withXslt(String)`, and `withXslt(InputStream)`.

**Extra elements hook** — subclass `NjamsProcessDiagramFactory` and override the empty
`drawExtraElements(NjamsProcessDiagramContext)` method to append additional SVG elements after all activities,
transitions, and groups have been drawn:

```java
public class MyDiagramFactory extends NjamsProcessDiagramFactory {
    public MyDiagramFactory(Njams njams) {
        super(njams);
    }

    @Override
    protected void drawExtraElements(NjamsProcessDiagramContext context) {
        // append custom nodes to context.getDoc()
    }
}
njams.model().setDiagramFactory(new MyDiagramFactory(njams));
```

**Fine-grained drawing overrides** — `NjamsProcessDiagramFactory` also exposes `drawActivity()`, `drawGroup()`, and
`drawTransition()` as `protected` methods. Override these in a subclass to alter how individual element types are
rendered.

**Routed (poly-line) transitions** — as an opt-in alternative, `PolylineProcessDiagramFactory` (a subclass of
`NjamsProcessDiagramFactory`) draws transitions as routed poly-lines instead of straight lines, so arrows do not overlap
activities, labels, or each other — useful for stepless bypass edges, choice fan-out, and convergence. Enable it per
client:

```java
njams.model().setDiagramFactory(new PolylineProcessDiagramFactory(njams));
```

See [Poly-line process-diagram routing](Polyline-Process-Diagram-Routing) for details and examples.

## How can I use password encoding for configuration files <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.0.1</kbd>

1. Run: `java -jar njams-sdk-4.x.x.jar YOUR_NOT_ENCODED_VALUE`
2. The output will show something like:
   ```
   This is the encoded argument:
       '??0190029006d0048004c0055000c0017002d00090005006a004d007100b500bd' (without '') for 'foo'.
   ```
   If encoding fails, you will see `The argument: 'foo' could not be encoded correctly.`

   > **Note:** Do not prepend `??` to the value you want to encode — the `??` prefix is the marker the SDK uses to
   detect encoded values.

3. Replace the corresponding value in your configuration file with the encoded value. The SDK decodes it automatically
   when needed.

## Does the client path need to be unique

Yes. The client path uniquely identifies a `Njams` instance in the nJAMS infrastructure. The server and the SDK's
communication layer use it as an address to route commands back to the correct client. Every `Njams` instance must be
initialized with a path that is unique across all connected clients.

## How to use data masking

Data masking applies Java regex patterns (`java.util.regex.Pattern`) to activity payload fields before they are sent to
the nJAMS server. Any substring matching a rule is replaced with asterisks.

Masking applies per `Njams` instance: each instance masks with the rules from its own settings and configuration,
plus the rules added to it from code. Rules of one instance never affect another instance in the same JVM.

Masking rules can come from these sources:

- **Settings properties** — rules defined via `njams.sdk.datamasking.regex.<name>` (see [Data Masking](#data-masking)
  above) apply to the instance whose settings define them.
- **Dynamic configuration** — rules stored in `configuration.json` can be updated at runtime through the nJAMS server UI
  without restarting the client.
- **Code** — rules added via `njams.configuration().dataMasking()` (see [Adding rules from code](#adding-rules-from-code)).

Rules from settings take precedence over rules from the dynamic configuration.

### Configuring rules via settings properties

Add one property per rule. The name after the last `.` is a free-form label used to identify the rule:

```properties
njams.sdk.datamasking.regex.maskPasswords=password\s*=\s*\S+
njams.sdk.datamasking.regex.maskTokens=token\s*=\s*\S+
```

Any activity field value containing a substring like `password=secret123` will have that part replaced with asterisks.

### Configuring rules via configuration.json

1. Stop the client.
2. Open the JSON file used for dynamic configuration (tracepoints, log modes, etc.). By default this is
   `configuration.json`. The path can be changed via `njams.sdk.configuration.file.file`.
3. Add your masking patterns in the `dataMasking` array:
   ```json
   "dataMasking": [
     "<requesturi>(\\p{Alpha}|/|\\p{Digit})*</requesturi>",
     "<requesturl>(\\p{Alpha}|/|\\p{Digit}|:|-)*</requesturl>"
   ]
   ```

> **Note:** If the client has not been started yet or no server-side configuration changes have been made, the file may
> not exist. Create it manually with this minimum content:
> ```json
> {
>   "logMode": "COMPLETE",
>   "processes": {},
>   "dataMasking": [],
>   "recording": true
> }
> ```

### Adding rules from code

Rules can also be added to an instance from code, before or after it is started; they apply to that instance only and
stay until removed with `removePatterns()`:

```java
njams.configuration().dataMasking().addPattern("maskIban", "IBAN: \\p{Alpha}{2}\\p{Digit}+");
```

`njams.sdk.datamasking.enabled=false` does not disable rules added from code.

### Which fields are masked

The following activity fields are subject to data masking:

- `TraceInput`, `TraceOutput`
- `EventMessage`, `EventCode`, `EventPayload`, `EventStackTrace`
- `StartData`
- `CorrelationLogId`, `ExternalLogId`, `ParentLogId`
- `BusinessObject`, `BusinessService`
- All other attributes

## How to use the Argos feature <kbd style="background-color:#cf222e;color:#fff;border-color:#cf222e">deprecated 6.0.0</kbd> <kbd style="background-color:#2da44e;color:#fff;border-color:#2da44e">since 4.11.0</kbd>

The Argos feature allows the SDK to send JVM and custom application metrics to an nJAMS Agent. After `Njams.start()`,
the Argos sender starts automatically and transmits collected metrics every 10 seconds. Configure the agent connection
via the settings properties (see [Argos / Metrics](#argos--metrics) above).

By default, the Argos sender is enabled but no collectors are registered. The SDK ships with a built-in `JVMCollector`
for standard JVM metrics. Register it before or after starting the `Njams` instance:

```java
JVMCollector jvmCollector = new JVMCollector("myId", "JVM Metrics", "jvm");
njams.argos().add(jvmCollector);
```

To send custom metrics, implement two classes:

- A metric class extending `ArgosMetric` — holds your metric values as a POJO.
- A collector class extending `ArgosCollector` — implements the `create()` method to produce a metric instance on each
  collection cycle.

Register your collector via `njams.argos().add(yourCollector)` (since 6.0.0; the former
`njams.addArgosCollector(...)` was removed in 6.1.0). Use the built-in `JVMCollector` in package
`com.im.njams.sdk.argos` as a reference implementation.

## How to set the activity mapping

`ActivityModel` has a `mapping` attribute that is displayed in the nJAMS UI when you click on an activity. The content
can take three forms; the UI selects the appropriate viewer automatically:

| Content                                           | UI viewer               |
|---------------------------------------------------|-------------------------|
| JSON object with `name` and `entries` at the root | Interactive tree viewer |
| Any other valid JSON                              | JSON viewer             |
| Plain text                                        | Text editor             |

### Tree viewer format

To trigger the tree viewer, the root object must have a `name` (the root node label) and an `entries` array. Each entry
is either a **leaf** — carrying a `name` and a `value` — or a **branch** — carrying a `name` and its own nested`entries`
array:

```json
{
  "name": "root",
  "entries": [
    {
      "name": "leafNode",
      "value": "someValue"
    },
    {
      "name": "branchNode",
      "entries": [
        {
          "name": "child",
          "value": "childValue"
        }
      ]
    }
  ]
}
```

The following example maps the structure of an XSLT stylesheet, where the `entries` hierarchy mirrors the XML element
nesting:

```json
{
  "name": "stylesheet",
  "entries": [
    {
      "name": "version",
      "value": "2.0"
    },
    {
      "name": "param",
      "entries": [
        {
          "name": "name",
          "value": "Start"
        }
      ]
    },
    {
      "name": "template",
      "entries": [
        {
          "name": "match",
          "value": "/"
        },
        {
          "name": "name",
          "value": "Log-input"
        },
        {
          "name": "ActivityInput",
          "entries": [
            {
              "name": "message",
              "entries": [
                {
                  "name": "value-of",
                  "entries": [
                    {
                      "name": "select",
                      "value": "concat(\"Other: \", $Start/tns2:movieName, \" Genre: \", $Start/tns2:genre, \" Year: \", string($Start/tns2:year))"
                    }
                  ]
                }
              ]
            }
          ]
        }
      ]
    }
  ]
}
```

### Building the tree-viewer JSON with the SDK

Rather than assembling and serialising this JSON by hand, use `com.im.njams.sdk.model.ActivityMapping`. It produces the
correct tree-viewer structure in two ways, and the result can be passed straight to `ActivityModel.setMapping(...)`.

**Builder** — construct the tree node by node. Sibling nodes chain on the same builder; a branch's children are
populated through the lambda passed to `branch(...)`:

```java
activity.setMapping(ActivityMapping.builder("stylesheet")
    .leaf("version", "2.0")
    .branch("template", t -> t
        .leaf("match", "/")
        .branch("ActivityInput", a -> a.leaf("message", "...")))
    .build());
```

**From an object** — derive the tree automatically from an arbitrary object, analogous to JSON serialisation: scalar
values become leaves, nested objects and collections become branches (collection elements are named by their index),
recursively to arbitrary depth:

```java
activity.setMapping(ActivityMapping.fromObject("person", myObject));
```

**From a JSON string** — when you already have arbitrary JSON, `fromPlainJson(...)` derives the tree from it using the
same rules as `fromObject` (objects and arrays become branches, scalars become leaves):

```java
activity.setMapping(ActivityMapping.fromPlainJson("person", myJsonString));
```

Call `toJson()` on any result (or on the builder directly) if you need the raw string for `setMapping(String)`.

## How to set the activity configuration

`ActivityModel` has a `config` attribute displayed in the nJAMS UI when you click on an activity, in the lower **Config
** tab.

The attribute accepts either plain text or JSON. JSON content is rendered as an interactive tree in the UI; plain text
is shown in a text editor.

### Example

The following example shows a typical JMS activity configuration with session attributes, configurable headers, and a
global variable reference for the destination queue:

```json
{
  "PermittedMessageType": {
    "PermittedMessageType": "XML Text"
  },
  "SessionAttributes": {
    "SessionAttributes": {
      "transacted": {
        "transacted": "false"
      },
      "acknowledgeMode": {
        "acknowledgeMode": "1"
      },
      "maxSessions": {
        "maxSessions": "1"
      },
      "destination": {
        "destination": "%%Connections/OrderService_C1/Queue_OrderEntry_C1%%"
      }
    }
  },
  "ConfigurableHeaders": {
    "ConfigurableHeaders": {
      "JMSDeliveryMode": {
        "JMSDeliveryMode": "PERSISTENT"
      },
      "JMSExpiration": {
        "JMSExpiration": "0"
      },
      "JMSPriority": {
        "JMSPriority": "4"
      }
    }
  },
  "ConnectionReference": {
    "ConnectionReference": "/Connections/JMS Connection.sharedjmscon"
  },
  "OutDataxsdString": {
    "OutDataxsdString": {
      "ref": {
        "ref": "pfx3:order"
      }
    }
  }
}
```

### Global variable references

Activity configurations can contain global variable references and the nJAMS server UI can offer to show either the
variables or the resolved values if the client provides that. To enable this, the client must provide global
variable values to the SDK.

#### Customizing the matching pattern

The reference syntax for variables is not fixed. A client can define its own matching pattern as a
regular expression via `njams.model().setGlobalVariablesPattern(String)` (since 6.0.0; the former
`njams.setGlobalVariablesPattern(...)` was removed in 6.1.0). The pattern is transported to the nJAMS server
with the project message and used there to detect and replace references; when no pattern is set, showing values
instead of variables is not supported. The pattern must be set before `start()`.

The pattern must use named groups:

| Group      | Required | Meaning                                                                                  |
|------------|----------|------------------------------------------------------------------------------------------|
| `full`     | yes      | the entire reference, including delimiters                                                |
| `name`     | yes      | the variable name to look up                                                              |
| `default`  | no       | a fallback value when the variable is unset                                               |
| `optional` | no       | marks the reference as optional: any non-blank match means optional, otherwise mandatory |

A pattern for references such as `{{name}}`, `{{?name}}`, `{{sys:name}}`, or `{{name:fallback}}` could look like:

```
(?<full>\{\{(?<optional>\?)?(?<name>(?:(?:sys|env):)?[^}:]+)(?::(?<default>[^}]+))?\}\})
```

Here the leading `?` in `{{?name}}` is captured into the `optional` group, so the reference is treated as optional;
references without it leave the group empty and are mandatory.

`setGlobalVariablesPattern` validates the argument immediately: it must be a compilable regular expression that
declares at least the `full` and `name` groups, otherwise an `NjamsSdkRuntimeException` is thrown. Passing `null`
clears the pattern.

## How do I choose activity IDs

Every activity in a `ProcessModel` carries an **id** that you supply — the SDK never generates it. This id is
the activity's stable identity: it keys the model, builds transition and instance ids, and — most importantly
— it is the key under which the SDK's persisted **Configuration** (tracepoints, data extracts, and log modes,
stored per `process path + activity id`) is matched at runtime. If an activity's id is not reproducible across
restarts, that persisted configuration becomes orphaned and silently stops taking effect.

This persisted SDK Configuration is **not** the activity's `config` attribute described under
[How to set the activity configuration](#how-to-set-the-activity-configuration) — that attribute describes the
activity in your runtime system, whereas the Configuration here controls the SDK's own behaviour for a job and
its activities.

For what the id is used for, why a stable id matters, and how to pick a good one, see
[Activity IDs](Activity-IDs).

## Can a single job be used from multiple threads

Yes, with one rule about granularity — but note that this is a contract **guaranteed only since
6.0.0**. Before 6.0.0 there was no thread-safety guarantee for `Job`, `Activity`, or `Group` at all:
concurrent use of a single job from multiple threads could lose updates or corrupt state, so callers
had to confine each job to one thread or synchronize externally. From 6.0.0 onward the following holds.

A `Job` is the shared unit of concurrency: several threads may
concurrently create activities and groups in the **same** job — for example when monitoring parallel
branch execution (parallel split, multicast, recipient list, …) under one job — and record into their
**own** `Activity` / `Group` instances. The job-level state that recording updates as a side effect
(status and maximum severity, the instrumentation and trace flags, the estimated message size, attributes,
the captured activity error, and the `metadata()` fields) is synchronized internally and safe for
concurrent use.

An individual `Activity` or `Group` instance, however, is **thread-confined**: it is meant to be used by a
single thread, and the SDK does not synchronize mutation of one instance. The intended pattern for parallel
monitoring is therefore *one activity/group instance per thread within a shared job*:

```java
// one shared job; each parallel branch records into its own activity instance
for (Branch branch : parallelBranches) {
    executor.submit(() -> {
        Activity activity = job.activities().create(branch.model()).build(); // safe: creation is synchronized
        activity.processInput(branch.input());                          // safe: activity is thread-confined
        // ... record this branch ...
        activity.end();
    });
}
```

If you genuinely need to share a single activity or group instance across threads (including calling
`Group.iterate()` on the same group from several threads), you must synchronize those calls yourself.

## How can I test my instrumented application or inspect what the SDK sends

Two lightweight options let you exercise instrumented code without a running nJAMS server.

**Dump every outbound message to disk.** Set `njams.sdk.debug.messagedir` to a directory path. Every
message the SDK sends — project, log and trace messages — is then written as an individual `.json` file
(its logical headers plus the JSON body) into a per-run subdirectory named `yyyyMMdd-HHmmss` under that
path. This is the simplest way to verify *what* the client would emit. It is for development and debugging
only and is completely inert when the setting is absent, so it can be left unset in production.

**Run against a no-op transport in unit tests.** For automated tests you usually want no real connection
at all. A communication transport is selected via `njams.sdk.communication` and resolved through the Java
service loader (SPI), so a test can provide a minimal `AbstractSender` implementation that simply discards
(or records) the messages handed to its `send(...)` method and select it via that setting. A real `Njams`
instance can then be started and driven end to end — creating jobs, activities and groups — without a
server. The SDK's own test suite uses exactly this approach (a no-op `TestSender`); inject a mock or spy
into it to assert on the messages your application produces.


