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
which is what gets published. Check the binary works with:

```shell
taxi-cli/native-smoke-test.sh taxi-cli/target/taxi
```

A binary only runs on the platform it was built on, so the release pipeline builds one per platform
(see `build-taxi-cli-native-*` in `.gitlab-ci.yml`), uploads them to repo.orbitalhq.com, and then
uses [JReleaser](https://jreleaser.org) (`jreleaser.yml`) to release them on SDKMAN and Homebrew.

## Testing
