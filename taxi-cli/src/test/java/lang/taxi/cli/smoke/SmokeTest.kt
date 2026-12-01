package lang.taxi.cli.smoke

import org.junit.jupiter.api.extension.ExtendWith

/**
 * Marks a class of smoke tests, which run the built taxi CLI as a real process.
 * Test methods can take a [TaxiCli] parameter to run it.
 *
 * [commands] lists the CLI commands the class tests. Every command the CLI has must be listed by
 * at least one class (checked by [CommandCoverageIT]). Leave it empty for tests of behaviour that
 * isn't one command, such as `--help`.
 *
 * Classes must be named `*IT`, so that they run with the other smoke tests (by maven-failsafe) and not
 * with the unit tests.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ExtendWith(TaxiCliExtension::class)
annotation class SmokeTest(vararg val commands: String)

/**
 * Tag for smoke tests that need the public internet (eg., to fetch a `github:` dependency).
 * Leave them out with `-DexcludedGroups=network`.
 */
const val NETWORK = "network"

/**
 * Runs a smoke test (or a class of them) against one distribution only. Everything else runs against both.
 * Say why in [reason], eg: "external plugins are jars, which only the Java version can load".
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class OnlyOn(val distribution: Distribution, val reason: String)
