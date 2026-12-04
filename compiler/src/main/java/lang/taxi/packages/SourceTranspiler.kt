package lang.taxi.packages

import lang.taxi.sources.SourceCode

/**
 * Transpiles the files a project keeps in another format to Taxi, when [TaxiSourcesLoader] loads the project.
 * A project names these files under `additionalSources` in its `taxi.conf`.
 *
 * Transpilers are found with [java.util.ServiceLoader]. The module that provides one lists its class in
 * `META-INF/services/lang.taxi.packages.SourceTranspiler`, so a transpiler is used wherever its
 * module is on the classpath. The compiler can't depend on those modules, as they depend on the compiler.
 */
interface SourceTranspiler {
   /**
    * The Taxi transpiled from the project's files. Empty when the project has none of the files this transpiler reads.
    *
    * A source given for several projects, with the same name and content, is kept once when [TaxiSourcesLoader] loads
    * them together, so a transpiler can give each project the declarations its transpiled Taxi uses.
    */
   fun transpile(project: TaxiPackageProject): List<SourceCode>
}
