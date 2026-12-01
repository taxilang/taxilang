## Installing Taxi CLI
Taxi CLI is the command line tool for running taxi builds.

The fastest way to install Taxi is the install script. It downloads a native binary
(for Linux x86_64 and macOS on Apple Silicon), so Java isn't needed:

```shell
curl -fsSL https://taxilang.org/install.sh | sh
taxi
```

Or, using [sdkman](https://sdkman.io/install), which also has a Java version of Taxi for other platforms:

```shell
sdk i taxi
taxi
```

For more information, see [our docs](https://taxilang.org/docs/taxi-cli/taxi-cli-intro)

## Building the native binary

The native binary is built with [GraalVM](https://www.graalvm.org/) (JDK 25), using the `native` Maven profile.
`JAVA_HOME` must point at a GraalVM JDK. SDKMAN has them: they're the Java versions ending in `-graal`
in `sdk list java`.

```shell
# From the root of the repository
./mvnw install -pl taxi-cli -am -DskipTests
./mvnw package -pl taxi-cli -Pnative -DskipTests
```

This creates `taxi-cli/target/taxi` (the binary), and `taxi-cli/target/taxi-cli-<version>-<platform>.zip`,
which is what gets published. Check the binary works by running the smoke tests against it (see Testing, below).

### Downloading the latest build of develop

CI builds the native binary on every commit to `develop`. The latest build can be downloaded from the job artifacts:

* Linux (x86_64): https://gitlab.com/taxi-lang/taxi-lang/-/jobs/artifacts/develop/raw/taxi-cli/target/taxi-linux-x86_64.zip?job=build-taxi-cli-native-linux
* macOS (Apple Silicon): https://gitlab.com/taxi-lang/taxi-lang/-/jobs/artifacts/develop/raw/taxi-cli/target/taxi-osx-aarch_64.zip?job=build-taxi-cli-native-macos

Unzip it, and run `taxi/bin/taxi`. These are unreleased builds, and GitLab deletes old ones after a while.

A binary only runs on the platform it was built on, so the release pipeline builds one per platform
(see `build-taxi-cli-native-*` in `.gitlab-ci.yml`), uploads them to repo.orbitalhq.com, and then
uses [JReleaser](https://jreleaser.org) (`jreleaser.yml`) to release them on SDKMAN and Homebrew.

## Testing

`./mvnw test -pl taxi-cli` runs the unit tests.

### Smoke tests

The smoke tests run the built `taxi` CLI as a real process, the way a user would: each test creates a
project in its own directory, runs commands against it, and checks the exit code, the output and the files
written. They're in `src/test/java/lang/taxi/cli/smoke`, are named `*IT`, and are run by maven-failsafe
after the CLI has been packaged.

The CLI ships two ways, and the smoke tests run against each:

- **Java**: the launcher script in `target/appassembler/bin/taxi`, built by every build
- **Native**: the GraalVM binary in `target/taxi`, built with `-Pnative` (see above)

```shell
# Against the Java version
./mvnw verify -pl taxi-cli

# Against both. Needs a GraalVM JDK as JAVA_HOME
./mvnw verify -pl taxi-cli -Pnative

# Leave out the tests that need the internet (eg., to fetch a github: dependency)
./mvnw verify -pl taxi-cli -DexcludedGroups=network
```

The results for each version are in `target/failsafe-reports/java` and `target/failsafe-reports/native`,
and each test's files (including the output of every command it ran) are kept in
`target/smoke-tests/<java|native>/<test class>/<test>`. To run a smoke test from an IDE, build the CLI
first, and set `-Dtaxi.cli.distribution=native` to test the native binary (the default is `java`).
`-DskipTests` skips them, along with the unit tests.

**Every new command or CLI option gets a smoke test**, which runs against both versions. Add a test to the
class for that command, or a new class annotated `@SmokeTest("<command>")`. A test that only applies to one
version is marked `@OnlyOn(Distribution.NATIVE, reason = "...")` (or `JAVA`), with the reason. The build
fails if a command that `taxi --help` lists has no `@SmokeTest` class.

These tests matter because the native binary can fail where the Java version works. Code that uses reflection,
such as a new config class read from `taxi.conf`, or a type that Jackson reads or writes, works on Java but
can fail only in the native binary, unless the native build knows about it
(see `src/main/resources/META-INF/native-image/org.taxilang/taxi-cli/reachability-metadata.json`).
The unit tests run on the JVM, so they won't catch this. The smoke tests will.
