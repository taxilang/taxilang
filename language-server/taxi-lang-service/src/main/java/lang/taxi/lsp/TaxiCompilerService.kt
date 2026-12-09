package lang.taxi.lsp

import com.google.common.base.Stopwatch
import lang.taxi.CompilationError
import lang.taxi.CompilationException
import lang.taxi.CompilationMessage
import lang.taxi.Compiler
import lang.taxi.ImportSymbolFilters
import lang.taxi.CompilerConfig
import lang.taxi.CompilerTokenCache
import lang.taxi.errors
import lang.taxi.linter.toLinterRules
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.sourceService.WorkspaceSourceService
import lang.taxi.packages.MalformedTaxiConfFileException
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.types.SourceNames
import lang.taxi.utils.log
import org.antlr.v4.runtime.CharStream
import org.antlr.v4.runtime.CharStreams
import org.eclipse.aether.collection.DependencyCollectionException
import org.eclipse.aether.resolution.ArtifactResolutionException
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.WorkDoneProgressBegin
import org.eclipse.lsp4j.WorkDoneProgressEnd
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.DiagnosticSeverity
import org.taxilang.packagemanager.DependencyProblem
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.nio.file.Path
import java.time.Duration
import java.util.*
import java.util.concurrent.atomic.AtomicReference

class TaxiCompilerService(
   // Pillar 1 (design note 5.1(a)): the language server runs the compiler in partial/tooling mode, so
   // a syntax error in one declaration no longer wipes out semantics for the rest of the file and
   // workspace. Interactive features (completion, hover, definition) keep working mid-keystroke.
   private val compilerConfig: CompilerConfig = CompilerConfig(partialCompilationEnabled = true),
) {
   private var taxiProjects: List<TaxiPackageProject> = emptyList()
   private lateinit var workspaceSourceService: WorkspaceSourceService

   /**
    * Compiler warnings that loading the sources already reported, so they're left out when compiling
    * (see [WorkspaceSourceService.reportedWarnings]).
    */
   @Volatile
   private var reportedWarnings: Map<String, Set<String>> = emptyMap()
   private val sources: MutableMap<URI, String> = mutableMapOf()
   private val charStreams: MutableMap<URI, CharStream> = mutableMapOf()

   /**
    * The content of documents the editor has changed, which may not be saved yet.
    * Put back after the sources are loaded again from disk, so unsaved changes aren't lost.
    */
   private val editorContent: MutableMap<URI, String> = mutableMapOf()

   private val lastSuccessfulCompilationResult: AtomicReference<CompilationResult> = AtomicReference();
   private val lastCompilationResult: AtomicReference<CompilationResult> = AtomicReference();

   private val tokenCache: CompilerTokenCache = CompilerTokenCache(
      // MP 27-Nov-24: Removing this, as it hasn't seemed to work.
      // Also, when this is enabled, we seem to be reporting errors complaining about the FAKE token
      // (e.g., recovery has failed), against a fake URI.
      // Because the WebUI now shows errors linked by URI, this means errors don't get reported.
      // An example of a reproducer model that triggers this condition is:
      // model Person {
      //  friends: [] // <--- this is the error
      //}
//      listOf(TokenInjectingErrorStrategy.parserCustomizer)
      emptyList()
   )
   val typeCompletionBuilder = TypeCompletionBuilder()

   private val compileTriggerSink = Sinks.many().unicast().onBackpressureBuffer<CompilationTrigger>()
   private val taxiConfDiagnostics = Sinks.many().replay().latest<DiagnosticMessagesWrapper>()
   val compilationResults: Flux<DiagnosticMessagesWrapper>

   private val compilationProgressSink = Sinks.many().unicast().onBackpressureBuffer<ProgressParams>()
   val compilationProgressEvents: Flux<ProgressParams> = compilationProgressSink.asFlux()

   fun lastSuccessfulCompilation(): CompilationResult? {
      return lastSuccessfulCompilationResult.get()?.let { compilationResult ->
         if (compilationResult.errors.errors().isNotEmpty()) {
            log().warn("The last successful compilation was not successful!")
         }
         compilationResult
      }
   }

   fun lastCompilation(): CompilationResult? {
      return lastCompilationResult.get()
   }

   init {
      taxiConfDiagnostics.emitNext(EmptyDiagnosticWrapper, Sinks.EmitFailureHandler.FAIL_FAST)
      val triggeredCompilationResults = compileTriggerSink.asFlux()
         .bufferTimeout(50, Duration.ofMillis(500))
         .map { triggers ->
            try {
               // Several reloads asked for close together (such as a branch switch changing many files) run once
               if (triggers.any { it.reloadSources }) {
                  reloadSourcesWithoutCompiling()
               }
               compile()
            } catch (e: Exception) {
               val writer = StringWriter()
               val printWriter = PrintWriter(writer)
               e.printStackTrace(printWriter)
               val errorMessage =
                  "An exception was thrown when compiling.  This is a bug in the compiler, and should be reported. \n${e.message} \n$writer"
               log().warn(errorMessage)
               CompilationResult(
                  Compiler(emptyList<CharStream>()), document = null, errors = listOf(
                     CompilationError(
                        0,
                        0,
                        errorMessage
                     )
                  ), countOfSources = 0, duration = Duration.ZERO
               )
            }
         }

      val taxiConfMessages = taxiConfDiagnostics.asFlux()

      // Note: Because this is combineLatest, we need both to emit a message
      // before a result is emitted.
      // If that becomes problematic, consider emitting empty states on startup
      compilationResults = Flux.combineLatest(triggeredCompilationResults, taxiConfMessages) { a, b ->
         FileDiagnosticMessageCollection()
            .fold(a)
            .fold(b)
      }
   }

   fun triggerAsyncCompilation(trigger: CompilationTrigger): Sinks.EmitResult {
      return this.compileTriggerSink.tryEmitNext(trigger)
   }

   fun source(uri: URI): String {
      return this.sources[uri] ?: error("Could not find source with url ${uri.toASCIIString()}")
   }

   fun isKnownSource(uri: URI): Boolean {
      return this.sources.containsKey(uri)
   }

   /**
    * Returns the URIs of known sources that share a trailing file name with the provided uri,
    * but are registered under a different URI.
    *
    * A non-empty result for a uri that isn't itself known is a strong signal that a client
    * is sending edits under a different URI than the one the workspace registered the file
    * with (eg., a file:// uri for a source registered under a workspace:// uri).
    */
   fun findKnownSourcesWithSameFileName(uri: URI): List<URI> {
      val fileName = uri.toASCIIString().substringAfterLast('/')
      return synchronized(this) { sources.keys.toList() }.filter { knownUri ->
         knownUri != uri && knownUri.toASCIIString().substringAfterLast('/') == fileName
      }
   }

   fun source(path: String): String {
      val uri = URI.create(SourceNames.normalize(path))
      return source(uri)
   }

   fun source(identifier: TextDocumentIdentifier): String {
      return source(identifier.uri)
   }

   private fun reloadSourcesWithoutCompiling() {
      val token = UUID.randomUUID().toString()
      fun cancelProgress(reason: String) {
         compilationProgressSink.tryEmitNext(
            ProgressParams().apply {
               value = Either.forLeft(WorkDoneProgressEnd().apply {
                  message = reason
               })
               setToken(token)
            }
         )
      }
      compilationProgressSink.tryEmitNext(
         ProgressParams().apply {
            value = Either.forLeft(WorkDoneProgressBegin().apply {
               title = "Updating project"
               cancellable = false
               message = "Resolving dependencies..."
            })
            setToken(token)
         }
      )
      // The sources are kept until the new ones are loaded, so a request from the editor meanwhile
      // (such as formatting) still finds its document
      try {
         // TODO.. starting to refactor to support mutliple taxi projects in VSCode
         this.taxiProjects = this.workspaceSourceService.loadProjects()
      } catch (e: MalformedTaxiConfFileException) {
         log().info("Cannot read taxi.conf file: ${e.path} - ${e.message}")
         clearSources()
         cancelProgress("taxi.conf file is invalid")
         val message = FileDiagnosticMessage(e.path, e.message, e.lineNumber)
         taxiConfDiagnostics.emitNext(message, Sinks.EmitFailureHandler.FAIL_FAST)
         return
      } catch (e:Exception) {
         log().error("Exception thrown while reading taxi projects - ${e::class.simpleName} - ${e.message}", e)
         clearSources()
         return
      }

      val loadedSources = try {
         this.workspaceSourceService.loadSources()
      } catch (e: DependencyCollectionException) { // Generally, these errors are caught above
         cancelProgress("Unable to collect requested dependencies: ${e.message}")
         this.workspaceSourceService.loadSources()
      } catch (e: ArtifactResolutionException) {
         cancelProgress("Unable to resolve requested dependencies: ${e.message}")
         this.workspaceSourceService.loadSources()
      } catch (e: Exception) {
         log().error("An error occurred loading the project - ${e::class.simpleName} - ${e.message}", e)
         cancelProgress("An error occurred loading the project: ${e.message}")
         this.workspaceSourceService.loadSources()
      }
      // At this point, the taxi.conf is valid. Dependencies that couldn't be resolved are
      // reported against the taxi.conf, and don't stop the sources loading.
      // Nor do files in other formats that couldn't be converted to Taxi, which are reported on those files.
      reportProjectProblems(this.workspaceSourceService.dependencyProblems(), this.workspaceSourceService.sourceMessages())
      reportedWarnings = this.workspaceSourceService.reportedWarnings()

      clearSources()
      loadedSources
         .flatMap { it.second }
         .forEach { sourceCode ->
            // Prefer operating on the path - less chances to screw up
            // the normalization of the URI, which seems to be getting
            // messed up somewhere
            if (sourceCode.path != null) {
               updateSource(sourceCode.path!!.toUri(), sourceCode.content)
            } else {
               // Not the overload for editor content: a source converted from another file has no path,
               // and keeping it would bring it back on later reloads after that file is deleted
               updateSource(URI.create(SourceNames.normalize(sourceCode.normalizedSourceName)), sourceCode.content)
            }
         }
      // Unsaved changes in the editor win over what's on disk
      synchronized(this) { editorContent.forEach { (uri, content) -> updateSource(uri, content) } }
      compilationProgressSink.tryEmitNext(
         ProgressParams().apply {
            value = Either.forLeft(WorkDoneProgressEnd().apply {
               message = "Project updated successfully"
            })
            setToken(token)
         }
      )

   }

   /**
    * Reports dependency problems against each project's taxi.conf, and problems loading the sources
    * (such as an OpenAPI spec that couldn't be converted) against the file each is about.
    * A project with no dependency problems gets an empty list, which clears anything reported earlier.
    * Problems on other files are cleared by not being reported again.
    */
   private fun reportProjectProblems(problems: List<DependencyProblem>, sourceMessages: List<CompilationMessage>) {
      val problemsByTaxiConf = problems.groupBy { it.project.taxiConfFile }
      val messages = FileDiagnosticMessageCollection()
      this.taxiProjects.mapNotNull { it.taxiConfFile }.forEach { taxiConfFile ->
         val diagnostics = problemsByTaxiConf[taxiConfFile].orEmpty().map { problem ->
            val severity = when (problem.severity) {
               DependencyProblem.Severity.ERROR -> DiagnosticSeverity.Error
               DependencyProblem.Severity.WARNING -> DiagnosticSeverity.Warning
            }
            FileDiagnosticMessage.lineDiagnostic(problem.message, problem.line, severity)
         }
         messages.fold(FileDiagnosticMessage(taxiConfFile, diagnostics))
      }
      messages.fold(sourceMessages.toDiagnostics())
      taxiConfDiagnostics.emitNext(messages, Sinks.EmitFailureHandler.FAIL_FAST)
   }

   /**
    * Whether a change to the file at [path] changes the sources, beyond `.taxi` files and taxi.conf:
    * see [WorkspaceSourceService.isProjectInputFile].
    */
   fun isProjectInputFile(path: Path): Boolean = workspaceSourceService.isProjectInputFile(path)

   /**
    * Whether the compiler holds a source in the directory at [uri], or below it.
    */
   fun hasSourcesUnder(uri: URI): Boolean {
      val directory = SourceNames.normalize(uri).trimEnd('/') + "/"
      return synchronized(this) { sources.keys.toList() }.any { SourceNames.normalize(it).startsWith(directory) }
   }

   /**
    * Loads the sources again and compiles them, off the caller's thread. Reloads asked for close together
    * (within the half second compilations are batched over) run once.
    */
   fun reloadSourcesAndTriggerCompilation(): Sinks.EmitResult {
      return this.triggerAsyncCompilation(CompilationTrigger(null, reloadSources = true))
   }

   /**
    * Compiles immediately
    * Note that the results are not emitted on the flux, meaning that they
    * are not pushed out to the listening LanguageServerClient
    */
   @Deprecated("Prefer reloadSourcesAndTriggerCompilation")
   fun reloadSourcesAndCompile(): CompilationResult {
      reloadSourcesWithoutCompiling()
      return this.compile()
   }

   // Sources are loaded again on the compilation thread while the editor sends changes, so access is synchronized
   @Synchronized
   private fun updateSource(uri: URI, content: String) {
      this.sources[uri] = content
      this.charStreams[uri] = CharStreams.fromString(content, uri.toASCIIString())
   }

   @Synchronized
   private fun clearSources() {
      this.sources.clear()
      this.charStreams.clear()
   }

   /**
    * Sets the content of a document from the editor. It's kept over later reloads from disk until
    * [documentClosed], so that unsaved changes aren't lost.
    */
   @Synchronized
   fun updateSource(path: String, content: String) {
      val uri = URI.create(SourceNames.normalize(path))
      editorContent[uri] = content
      updateSource(uri, content)
   }

   fun updateSource(identifier: TextDocumentIdentifier, content: String) {
      updateSource(identifier.uri, content)
   }

   /**
    * The editor closed the document, so reloads take its content from disk again.
    */
   @Synchronized
   fun documentClosed(path: String) {
      editorContent.remove(URI.create(SourceNames.normalize(path)))
   }

   fun compile(): CompilationResult {
      val (charStreams, compiler) = buildCompiler()
      val stopwatch = Stopwatch.createStarted()
      val compilationResult = try {

         val (messages, compiled) = compiler.compileWithMessages()

         CompilationResult(compiler, compiled, charStreams.size, stopwatch.elapsed(), messages)
      } catch (e: CompilationException) {
         CompilationResult(compiler, null, charStreams.size, stopwatch.elapsed(), e.errors)
      } catch (e: Exception) {
         log().error("An exception was thrown by the compiler - ${e.message}", e)
         CompilationResult(
            compiler,
            null,
            charStreams.size,
            stopwatch.elapsed(),
            listOf(CompilationError(1, 1, e.message ?: e.localizedMessage, null))
         )
      }
      lastCompilationResult.set(compilationResult)
      if (compilationResult.successful) {
         lastSuccessfulCompilationResult.set(compilationResult)
      }
      return compilationResult
   }

   private fun buildCompiler(): Pair<List<CharStream>, Compiler> {
      val charStreams = synchronized(this) { this.charStreams.values.toList() }
      // Naive implementation - grab all the linter rules from all the projects.
      val linterRules = taxiProjects.flatMap { it.linter.toLinterRules() }
         .distinct()
      val configWithTaxiProjectSettings = compilerConfig.copy(
         linterRuleConfiguration = linterRules
      )
      val compiler = Compiler(
         charStreams,
         emptyList(),
         tokenCache,
         configWithTaxiProjectSettings,
         ImportSymbolFilters.IncludeEverything,
         reportedWarnings
      )
      return Pair(charStreams, compiler)
   }

   fun getOrComputeLastCompilationResult(): CompilationResult {
      if (lastCompilationResult.get() == null) {
         compile()
      }
      return lastCompilationResult.get()
   }

   /**
    * Will use the last compilation result if present, and contains
    * the requested uri.
    * If the compilation result doesn't contain the uri, a compilation pass
    * is immediately forced.
    * If after that compilation, the uri still isn't present, a message is logged
    */
   fun getOrComputeLastCompilationResult(uriToAssertIsPreset: String): CompilationResult {
      val lastResult = getOrComputeLastCompilationResult()
      val compilerShouldKnowFile = uriToAssertIsPreset.endsWith("taxi")
      if (lastResult.containsTokensForSource(uriToAssertIsPreset) || !compilerShouldKnowFile) {
         return lastResult
      }
      // The requested uri wasn't present - maybe we're waiting on a compilation.
      val forcedCompilationResult = compile()
      if (!forcedCompilationResult.containsTokensForSource(uriToAssertIsPreset)) {
         log().info("The requested uri $uriToAssertIsPreset is not known to the compiler")
      }
      return forcedCompilationResult
   }

   /**
    * Initialize the compiler service, loading sources from the source service.
    * Note: Because of initialization order implicit in the LSP startup sequences,
    * the source service cannot be injected at creation time.
    */
   fun initialize(sourceService: WorkspaceSourceService) {
      this.workspaceSourceService = sourceService
      reloadSourcesWithoutCompiling()
   }

}
