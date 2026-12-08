package lang.taxi.lsp.sourceService

import lang.taxi.CompilationMessage
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import org.taxilang.packagemanager.DependencyProblem
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.services.LanguageClient
import java.nio.file.Path

/**
 * Responsible for providing a list of URIs and their
 * source content, which is fed to the compiler.
 *
 * If working with a VSCode instance, the FileBasedWorkspaceSourceService
 * is what you want.
 *
 * If you're working in a web environment with multiple clients, you're gonna
 * need something more robust, which can handle multiple active editors
 */
interface WorkspaceSourceService {
   /**
    * Returns all the sources for the project in the workspace.
    * If there are dependencies expressed in the taxi.conf file, these are resolved
    */
    fun loadSources(): List<Pair<TaxiPackageProject?,Sequence<SourceCode>>>

   /**
     * Returns a TaxiPackageProject if one exists within the workspace.
     * In some cases - such as editors running without a taxi.conf,
     * or in schema federated services, the project doesn't exist.
     *
     * If returned, the dependencies are examined and loaded so they
     * are included in the source.
     */
    fun loadProjects(): List<TaxiPackageProject>

   /**
    * The problems found with the projects' dependencies when [loadSources] last ran.
    * Empty for a source service that doesn't resolve dependencies.
    */
   fun dependencyProblems(): List<DependencyProblem> = emptyList()

   /**
    * The problems found loading the projects' sources when [loadSources] last ran, such as an OpenAPI spec
    * or Avro schema that couldn't be converted to Taxi. Each is placed in the file it's about.
    * Empty for a source service that only loads Taxi files.
    */
   fun sourceMessages(): List<CompilationMessage> = emptyList()

   /**
    * Compiler warnings that [sourceMessages] already report, as of when [loadSources] last ran: their codes, by the
    * name of the source they're about (see [lang.taxi.packages.TaxiPackageSources.reportedWarnings]). The compiler
    * leaves them out, so each problem is shown once.
    */
   fun reportedWarnings(): Map<String, Set<String>> = emptyMap()

   /**
    * Whether a change to the file at [path] changes what [loadSources] returns, other than through `.taxi`
    * files and taxi.conf: a file in another format that a project converts to Taxi, or a settings file for one.
    * False for a source service that only loads Taxi files.
    */
   fun isProjectInputFile(path: Path): Boolean = false
}

interface WorkspaceSourceServiceFactory {
    fun build(params: InitializeParams, client:LanguageClient): WorkspaceSourceService
}


