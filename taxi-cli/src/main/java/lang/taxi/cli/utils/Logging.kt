package lang.taxi.cli.utils

import org.slf4j.Logger
import org.slf4j.LoggerFactory

fun Any.log(): Logger {
    return LoggerFactory.getLogger(this.javaClass)
}

/**
 * The logger for the result of a command (eg., "Compilation succeeded"), which is printed even with --quiet.
 */
const val RESULT_LOGGER = "lang.taxi.cli.Result"

val resultLog: Logger = LoggerFactory.getLogger(RESULT_LOGGER)
