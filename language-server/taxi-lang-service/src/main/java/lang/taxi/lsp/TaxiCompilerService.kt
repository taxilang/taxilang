package lang.taxi.lsp

import com.google.common.base.Stopwatch
import lang.taxi.CompilationError
import lang.taxi.CompilationException
import lang.taxi.Compiler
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
import org.taxilang.packagemanager.TaxiArtifactResolutionException
import org.taxilang.packagemanager.TaxiConfigurationException
import org.taxilang.packagemanager.TaxiDependencyCollectionException
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.nio.file.Path
import java.time.Duration
import java.util.*
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class TaxiCompilerService(
   // Pillar 1 (design note 5.1(a)): the language server runs the compiler in partial/tooling mode, so
   // a syntax error in one declaration no longer wipes out semantics for the rest of the file and
   // workspace. Interactive features (completion, hover, definition) keep working mid-keystroke.
   private val compilerConfig: CompilerConfig = CompilerConfig(partialCompilationEnabled = true),
) {
   private var taxiProjects: List<TaxiPackageProject> = emptyList()
   private lateinit var workspaceSourceService: WorkspaceSourceService
   private val sources: MutableMap<URI, String> = mutableMapOf()
   private val charStreams: MutableMap<URI, CharStream> = mutableMapOf()

   private val lastSuccessfulCompilationResult: AtomicReference<CompilationResult> = AtomicReference();
   private val lastCompilationResult: AtomicReference<CompilationResult> = AtomicReference();

   /**
    * Counts edits to [sources]. Every source update bumps it, and each compilation remembers the
    * count it compiled, so we can tell whether [lastCompilationResult] reflects the latest text.
    */
   private val sourceVersion = AtomicLong(0)

   /** The [sourceVersion] that [lastCompilationResult] was compiled from (-1 before any compilation). */
   @Volatile
   private var lastCompiledSourceVersion: Long = -1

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
         .map { _ ->
            try {
               // A request (eg., completion) may already have compiled the latest text - reuse it
               // rather than compiling the same sources twice.
               lastCompilationResultIfUpToDate() ?: compile()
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
      return this.sources.keys.filter { knownUri ->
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
      this.sources.clear()
      this.charStreams.clear()
      sourceVersion.incrementAndGet()
      try {
         // TODO.. starting to refactor to support mutliple taxi projects in VSCode
         this.taxiProjects = this.workspaceSourceService.loadProjects()
      } catch (e: MalformedTaxiConfFileException) {
         log().info("Cannot read taxi.conf file: ${e.path} - ${e.message}")
         cancelProgress("taxi.conf file is invalid")
         val message = FileDiagnosticMessage(e.path, e.message, e.lineNumber)
         taxiConfDiagnostics.emitNext(message, Sinks.EmitFailureHandler.FAIL_FAST)
         return
      } catch (e: TaxiArtifactResolutionException) {
         log().error("Cannot resolve dependencies for project ${e.project.identifier.id} - ${e.message}", e)
         reportTaxiConfigException(e)
      } catch (e: TaxiDependencyCollectionException) {
         log().error("Failed to collect dependencies for project ${e.project.identifier.id} - ${e.message}", e)
         reportTaxiConfigException(e)
      } catch (e:Exception) {
         log().error("Exception thrown while reading taxi projects - ${e::class.simpleName} - ${e.message}", e)
         return
      }

      val loadedSources = try {
         val loadedSources = this.workspaceSourceService.loadSources()
         // At this point, the taxi.conf is valid, and all deps have been resolved
         this.taxiProjects.forEach { it.taxiConfFile?.let { removeTaxiConfErrors(it) } }
         loadedSources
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

      loadedSources
         .flatMap { it.second }
         .forEach { sourceCode ->
            // Prefer operating on the path - less chances to screw up
            // the normalization of the URI, which seems to be getting
            // messed up somewhere
            if (sourceCode.path != null) {
               updateSource(sourceCode.path!!.toUri(), sourceCode.content)
            } else {
               updateSource(sourceCode.normalizedSourceName, sourceCode.content)
            }
         }
      compilationProgressSink.tryEmitNext(
         ProgressParams().apply {
            value = Either.forLeft(WorkDoneProgressEnd().apply {
               message = "Project updated successfully"
            })
            setToken(token)
         }
      )

   }

   private fun reportTaxiConfigException(e: TaxiConfigurationException) {
      if (e.project.taxiConfFile != null) {
         val message = FileDiagnosticMessage(
            e.project.taxiConfFile!!,
            e.message ?: "A ${e::class.simpleName} error occurred",
            null
         )
         taxiConfDiagnostics.emitNext(message, Sinks.EmitFailureHandler.FAIL_FAST)
      }
   }

   private fun removeTaxiConfErrors(path: Path) {
      reportTaxiConfMessages(FileDiagnosticMessage(path, emptyList()))
   }

   private fun reportTaxiConfMessages(message: FileDiagnosticMessage) {
      taxiConfDiagnostics.emitNext(message, Sinks.EmitFailureHandler.FAIL_FAST)
   }

   fun reloadSourcesAndTriggerCompilation(): Sinks.EmitResult {
      reloadSourcesWithoutCompiling()
      return this.triggerAsyncCompilation(CompilationTrigger(null))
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

   private fun updateSource(uri: URI, content: String) {
      this.sources[uri] = content
      this.charStreams[uri] = CharStreams.fromString(content, uri.toASCIIString())
      sourceVersion.incrementAndGet()
   }

   fun updateSource(path: String, content: String) {
      updateSource(URI.create(SourceNames.normalize(path)), content)
   }

   fun updateSource(identifier: TextDocumentIdentifier, content: String) {
      updateSource(identifier.uri, content)
   }

   fun compile(): CompilationResult {
      val compiledSourceVersion = sourceVersion.get()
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
      synchronized(this) {
         // Compilations can run concurrently (the background compile, and on-demand compiles from
         // requests). Don't let one that compiled older text replace a result from newer text.
         if (compiledSourceVersion >= lastCompiledSourceVersion) {
            lastCompilationResult.set(compilationResult)
            lastCompiledSourceVersion = compiledSourceVersion
            if (compilationResult.successful) {
               lastSuccessfulCompilationResult.set(compilationResult)
            }
         }
      }
      return compilationResult
   }

   /** The last compilation result, if it was compiled from the current sources; otherwise null. */
   private fun lastCompilationResultIfUpToDate(): CompilationResult? {
      val result = lastCompilationResult.get() ?: return null
      return if (lastCompiledSourceVersion == sourceVersion.get()) result else null
   }

   private fun buildCompiler(): Pair<List<CharStream>, Compiler> {
      val charStreams = this.charStreams.values.toList()
      // Naive implementation - grab all the linter rules from all the projects.
      val linterRules = taxiProjects.flatMap { it.linter.toLinterRules() }
         .distinct()
      val configWithTaxiProjectSettings = compilerConfig.copy(
         linterRuleConfiguration = linterRules
      )
      val compiler = Compiler(charStreams, tokenCache = tokenCache, config = configWithTaxiProjectSettings)
      return Pair(charStreams, compiler)
   }

   /**
    * Returns a compilation of the current sources.
    *
    * Edits are compiled in the background after a short delay, so a request that arrives straight
    * after a keystroke (eg., completion after typing `::`) would otherwise see the text from before
    * the keystroke. When the sources have changed since the last compilation, we compile now.
    */
   fun getOrComputeLastCompilationResult(): CompilationResult {
      return lastCompilationResultIfUpToDate() ?: compile()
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
