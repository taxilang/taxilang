package org.taxilang.packagemanager

import lang.taxi.packages.PackageIdentifier
import java.nio.file.Path

/**
 * Allows callers to resolve Taxi packages from a workspace (e.g. an IDE with multiple
 * open projects) rather than from the local repository cache.
 *
 * This is a Taxi-owned abstraction that keeps Aether's WorkspaceReader interface
 * fully encapsulated inside package-manager, preventing it from leaking into the
 * public API of TaxiSourcesLoader and the compiler module.
 */
fun interface TaxiWorkspaceReader {
   fun findPackage(identifier: PackageIdentifier): Path?
}
