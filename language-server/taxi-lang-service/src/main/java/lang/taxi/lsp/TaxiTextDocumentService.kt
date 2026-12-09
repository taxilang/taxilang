package lang.taxi.lsp

import lang.taxi.CompilationError
import lang.taxi.UnknownTokenReferenceException
import lang.taxi.lsp.sourceService.WorkspaceSourceService
import lang.taxi.lsp.sourceService.isWebIdeUri
import lang.taxi.lsp.utils.Ranges
import lang.taxi.packages.MalformedTaxiConfFileException
import lang.taxi.types.SourceNames
import lang.taxi.utils.log
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SemanticTokens
import org.eclipse.lsp4j.SemanticTokensDelta
import org.eclipse.lsp4j.SemanticTokensDeltaParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SemanticTokensRangeParams
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageClientAware
import org.eclipse.lsp4j.services.TextDocumentService
import org.http4k.core.body.Form
import java.net.URI
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture

object UnknownSource {
   // Must be a URI, or code services blow up
   const val UNKNOWN_SOURCE = "inmemory://unknown-source"
}

/**
 * A wrapper for a group of messages we want to display in the "Problems" panel inside VSCode
 */
interface DiagnosticMessagesWrapper {
   val countOfSources: Int
   val duration: Duration
   val messages: Map<String, List<Diagnostic>>
}

object EmptyDiagnosticWrapper : DiagnosticMessagesWrapper{
   override val countOfSources: Int = 0
   override val duration: Duration = Duration.ZERO
   override val messages: Map<String, List<Diagnostic>> = emptyMap()
}

class FileDiagnosticMessageCollection() : DiagnosticMessagesWrapper {
   private val _messages: MutableMap<String, List<Diagnostic>> = mutableMapOf()
   override var countOfSources = 0
      private set
   override var duration: Duration = Duration.ZERO
      private set

   override val messages: Map<String, List<Diagnostic>>
      get() = _messages.toMap()

   /**
    * Folds the other wrapper into this.
    *  - The messages for a file are added to any already held for it.
    *  - The countOfSources is appended.
    *  - The duration is max()'d
    */
   fun fold(wrapper: DiagnosticMessagesWrapper): FileDiagnosticMessageCollection {
      fold(wrapper.messages)
      this.duration = maxOf(duration, wrapper.duration)
      this.countOfSources += wrapper.countOfSources
      return this
   }

   /**
    * Adds diagnostics, grouped by the file each is about, to any already held for those files.
    */
   fun fold(messages: Map<String, List<Diagnostic>>): FileDiagnosticMessageCollection {
      messages.forEach { (sourceName, diagnostics) ->
         _messages[sourceName] = _messages[sourceName].orEmpty() + diagnostics
      }
      return this
   }


}

/**
 * A diagnostic message (ie., compilation error) on something other than a .taxi source file.
 * (eg: the taxi.conf file, or possibly a connections.conf etc)
 */
class FileDiagnosticMessage(private val path: Path, private val diagnostics: List<Diagnostic>) :
   DiagnosticMessagesWrapper {
   /**
    * @param lineNumber the 1-based line the message is about, as HOCON reports it
    */
   constructor(path: Path, message: String, lineNumber: Int?) : this(
      path,
      listOf(lineDiagnostic(message, lineNumber, DiagnosticSeverity.Error))
   )

   companion object {
      /**
       * @param lineNumber the 1-based line the message is about. Shown on the first line when null.
       */
      fun lineDiagnostic(message: String, lineNumber: Int?, severity: DiagnosticSeverity): Diagnostic {
         // LSP lines are 0-based
         return Diagnostic(Ranges.fullLine((lineNumber ?: 1) - 1), message, severity, null)
      }
   }

   override val countOfSources: Int = 1
   override val duration: Duration = Duration.ofSeconds(0)
   override val messages: Map<String, List<Diagnostic>>
      get() {
         val sourceName = SourceNames.normalize(path)
         return mapOf(sourceName to diagnostics.onEach { it.source = sourceName })
      }
}


/**
 * Triggers compilation from a changed path.
 * Note - use a URI, not a Path here, as the changed path may be
 * an imnemory:// file, when using a web-client LSP client.
 */
data class CompilationTrigger(
   val changedPath: URI?,
   /**
    * Whether to load the sources again (from disk, converting any files in other formats) before compiling.
    */
   val reloadSources: Boolean = false
)

class TaxiTextDocumentService(services: LspServicesConfig) : TextDocumentService,
   LanguageClientAware {
   constructor(compilerService: TaxiCompilerService) : this(LspServicesConfig(compilerService = compilerService))

   companion object {
      /**
       * HOCON configuration files that receive language server support
       * (completions, diagnostics, validation)
       */
      private val SUPPORTED_HOCON_FILES = setOf(
         "workspace.conf",
         "taxi.conf",
         "connections.conf",
         "services.conf",
         "env.conf",
         "auth.conf"
      )

      /**
       * Check if a URI corresponds to a supported HOCON configuration file
       */
      private fun isSupportedHoconFile(uri: String): Boolean {
         return SUPPORTED_HOCON_FILES.any { uri.endsWith(it) }
      }
   }

   val lastCompilationResult: CompilationResult
      get() {
         return this.compilerService.getOrComputeLastCompilationResult()
      }

   private var displayedMessages: List<PublishDiagnosticsParams> = emptyList()
   private lateinit var initializeParams: InitializeParams

   private val compilerService = services.compilerService
   private val completionService = services.completionService
   private val formattingService = services.formattingService
   private val gotoDefinitionService = services.gotoDefinitionService
   private val hoverService = services.hoverService
   private val codeActionService = services.codeActionService
   private val lintingService = services.lintingService
   private val signatureHelpService = services.signatureHelpService
   private val semanticTokenService = services.semanticTokenService
   private val taxiConfService = services.taxiConfService
   private lateinit var client: LanguageClient
   private var progressUpdatesService: ProgressUpdatesService? = null
   private var rootUri: String? = null

   // Store taxi.conf file contents for diagnostics
   private val taxiConfContents = mutableMapOf<String, String>()

   private var initialized: Boolean = false
   private var connected: Boolean = false

   init {

      compilerService.compilationResults
         .subscribe { compilationResult ->
            logCompilationResult(compilationResult)
            if (compilationResult is CompilationResult) {
               this.compilerMessages = compilationResult.errors
            }
            this.compilerErrorDiagnostics = compilationResult.messages
            publishDiagnosticMessages()
         }

      compilerService.compilationProgressEvents.subscribe { event ->
         progressUpdatesService?.let { progressService ->
            progressService.handleEvent(event)
         }

      }
   }

   private val ready: Boolean
      get() {
         return initialized && connected
      }

   var compilerMessages: List<CompilationError> = emptyList()
      private set

   private var compilerErrorDiagnostics: Map<String, List<Diagnostic>> = emptyMap()
   private var linterDiagnostics: Map<String, List<Diagnostic>> = emptyMap()
   private var taxiConfDiagnostics: Map<String, List<Diagnostic>> = emptyMap()

   fun forceCompilationNow():CompilationResult {
      return compilerService.compile()
   }

   override fun semanticTokensFull(params: SemanticTokensParams): CompletableFuture<SemanticTokens> {
      if (!params.textDocument.uri.endsWith(".taxi")) {
         return CompletableFuture.completedFuture(SemanticTokens(emptyList()))
      }
      val lastCompilationResult =
         compilerService.getOrComputeLastCompilationResult(uriToAssertIsPreset = params.textDocument.uri)
      return semanticTokenService.computeTokens(
         lastCompilationResult,
         compilerService.lastSuccessfulCompilation(),
         params.textDocument.uri,
         null
      )
   }

   override fun semanticTokensRange(params: SemanticTokensRangeParams): CompletableFuture<SemanticTokens> {
      if (!params.textDocument.uri.endsWith(".taxi")) {
         return CompletableFuture.completedFuture(SemanticTokens(emptyList()))
      }
      val lastCompilationResult =
         compilerService.getOrComputeLastCompilationResult(uriToAssertIsPreset = params.textDocument.uri)
      return semanticTokenService.computeTokens(
         lastCompilationResult,
         compilerService.lastSuccessfulCompilation(),
         params.textDocument.uri,
         params.range
      )
   }

   override fun semanticTokensFullDelta(params: SemanticTokensDeltaParams?): CompletableFuture<Either<SemanticTokens, SemanticTokensDelta>> {
      return super.semanticTokensFullDelta(params)
   }
   override fun codeAction(params: CodeActionParams): CompletableFuture<MutableList<Either<Command, CodeAction>>> {
      val lastCompilationResult =
         compilerService.getOrComputeLastCompilationResult(uriToAssertIsPreset = params.textDocument.uri)

      return codeActionService.getActions(lastCompilationResult, params)
   }

   override fun completion(position: CompletionParams): CompletableFuture<Either<MutableList<CompletionItem>, CompletionList>> {
      if (isSupportedHoconFile(position.textDocument.uri)) {
         // Handle HOCON config file completions
         val content = taxiConfContents[position.textDocument.uri] ?: ""
         val completionList = taxiConfService.getCompletions(position.textDocument.uri, content, position)
         return CompletableFuture.completedFuture(Either.forRight(completionList))
      }
      val lastCompilationResult =
         compilerService.getOrComputeLastCompilationResult(uriToAssertIsPreset = position.textDocument.uri)
      return completionService.computeCompletions(
         lastCompilationResult,
         position,
         compilerService.lastSuccessfulCompilation()
      )

   }

   override fun definition(params: DefinitionParams): CompletableFuture<Either<MutableList<out Location>, MutableList<out LocationLink>>> {
      if (isSupportedHoconFile(params.textDocument.uri)) {
         return CompletableFuture.completedFuture(Either.forLeft(mutableListOf()))
      }
      val lastCompilationResult = compilerService.getOrComputeLastCompilationResult()
      return gotoDefinitionService.definition(lastCompilationResult, params)
   }

   override fun hover(params: HoverParams): CompletableFuture<Hover> {
      if (isSupportedHoconFile(params.textDocument.uri)) {
         return CompletableFuture.completedFuture(Hover(MarkupContent("markdown", "")))
      }
      val lastCompilationResult = compilerService.getOrComputeLastCompilationResult()
      return try {
         hoverService.hover(lastCompilationResult, compilerService.lastSuccessfulCompilation(), params)
      } catch (unknownTokenException: UnknownTokenReferenceException) {
         // Try to reload just the once, and then re-attempt the hover call.
         // If it fails after that, then just let the exception get thrown to prevent
         // looping forever
         forceReload("Received a reference to an unknown file - ${unknownTokenException.providedSourcePath}")
         hoverService.hover(lastCompilationResult, compilerService.lastSuccessfulCompilation(), params)
      }
   }

   override fun signatureHelp(params: SignatureHelpParams): CompletableFuture<SignatureHelp> {
      val lastCompilationResult =
         compilerService.getOrComputeLastCompilationResult(uriToAssertIsPreset = params.textDocument.uri)
      return signatureHelpService.getSignatureHelp(
         lastCompilationResult,
         compilerService.lastSuccessfulCompilation(),
         params
      )
   }

   override fun formatting(params: DocumentFormattingParams): CompletableFuture<MutableList<out TextEdit>> {
      if (isSupportedHoconFile(params.textDocument.uri)) {
         return CompletableFuture.completedFuture(mutableListOf())
      }
      val content = compilerService.source(params.textDocument.uri)
      return formattingService.getChanges(content, params.options)
   }

   override fun didOpen(params: DidOpenTextDocumentParams) {
      // Handle supported HOCON config files separately
      if (isSupportedHoconFile(params.textDocument.uri)) {
         taxiConfContents[params.textDocument.uri] = params.textDocument.text
         computeTaxiConfDiagnostics(params.textDocument.uri, params.textDocument.text)
         publishDiagnosticMessages()
         return
      }

      computeLinterMessages(params.textDocument.uri)
      publishDiagnosticMessages()

      // The user has just opened a new file in a browser.  Create it as an empty file
      // This prevents errors later, when attempts to complete are made.
      if (isWebIdeUri(params.textDocument.uri)) {
         triggerCompilation(params.textDocument.uri, params.textDocument.text)
      }
   }

   private fun computeLinterMessages(documentUri: String) {
      val normalizedUri = SourceNames.normalize(documentUri)
      val uri = URI.create(normalizedUri)

      this.linterDiagnostics = try {
         val insight = lintingService.computeInsightFor(uri, compilerService.getOrComputeLastCompilationResult())
         mapOf(normalizedUri to insight)
      } catch (exception: Exception) {
         mapOf(normalizedUri to emptyList()) // Provide a fallback or empty result
      }
   }

   private fun computeTaxiConfDiagnostics(documentUri: String, content: String) {
      val normalizedUri = SourceNames.normalize(documentUri)
      val diagnostics = taxiConfService.getDiagnostics(normalizedUri, content)
      this.taxiConfDiagnostics = mapOf(normalizedUri to diagnostics)
   }


   override fun didSave(params: DidSaveTextDocumentParams) {
      // We only retrigger full reload on save of a the taxi.conf
      // as it's an expensive operation.
      val sourceName = params.textDocument.uri
      if (sourceName.endsWith("taxi.conf")) {
         forceReload("taxi.conf has changed - reloading")
      }
   }

   fun forceReload(reason: String) {
      client.logMessage(
         MessageParams(
            MessageType.Info,
            reason
         )
      )
      compilerService.reloadSourcesAndTriggerCompilation()
   }

   override fun didClose(params: DidCloseTextDocumentParams) {
      // Clean up HOCON config file caches
      if (isSupportedHoconFile(params.textDocument.uri)) {
         taxiConfContents.remove(params.textDocument.uri)
         taxiConfService.clearCache(params.textDocument.uri)
      } else {
         compilerService.documentClosed(params.textDocument.uri)
      }
   }

   override fun didChange(params: DidChangeTextDocumentParams) {
      if (params.contentChanges.size > 1) {
         error("Multiple changes not supported yet")
      }
      val change = params.contentChanges.first()
      if (change.range != null) {
         error("Ranged changes not yet supported")
      }
      val content = change.text
      val sourceName = params.textDocument.uri


      if (isSupportedHoconFile(sourceName)) {
         // Store the content and compute diagnostics in real-time for supported HOCON files
         taxiConfContents[sourceName] = content
         computeTaxiConfDiagnostics(sourceName, content)
         publishDiagnosticMessages()
      } else {
         triggerCompilation(params.textDocument, content)
      }
   }

   private fun triggerCompilation(textDocument: TextDocumentIdentifier, content: String) {
      triggerCompilation(textDocument.uri, content)
   }

   private fun triggerCompilation(textDocumentUri: String, content: String) {
      val documentUri = URI.create(SourceNames.normalize(textDocumentUri))
      warnIfDocumentShadowsKnownSource(documentUri)
      compilerService.updateSource(textDocumentUri, content)
      this.compilerService.triggerAsyncCompilation(CompilationTrigger(documentUri))
   }

   /**
    * Updating a source under a URI the compiler doesn't know registers a new source.
    * If that URI shares its file name with an already-registered source, the likely cause is a
    * client sending edits under a different URI than the one the workspace registered the file
    * with (eg., a file:// uri for a source registered under a workspace:// uri). The same file
    * then gets compiled twice, and every symbol in it reports a duplicate declaration error.
    *
    * We deliberately do not remap the edit onto the existing source - guessing the client's
    * intent invites subtle inconsistencies. Instead we warn loudly, on both the server log and
    * the client, because this indicates a bug in the client's uri handling.
    */
   private fun warnIfDocumentShadowsKnownSource(documentUri: URI) {
      if (compilerService.isKnownSource(documentUri)) {
         return
      }
      val shadowedSources = compilerService.findKnownSourcesWithSameFileName(documentUri)
      if (shadowedSources.isEmpty()) {
         return
      }
      val message =
         "Received an edit for ${documentUri.toASCIIString()}, which is not a source the compiler knows about, " +
            "but it has the same file name as: ${shadowedSources.joinToString(", ") { it.toASCIIString() }}. " +
            "The edit will be registered as a new source, which will cause duplicate symbol errors if this is actually the same file. " +
            "This suggests the editor client is sending edits under a different URI than the one the workspace sources were registered with."
      log().error(message)
      if (connected) {
         client.logMessage(MessageParams(MessageType.Error, message))
      }
   }


   // This is a very non-performant first pass.
// We're compiling the entire workspace every time we get a request, which is
// on every keypress.
// We need to find a way to only recompile the document that has changed
   @Deprecated("Use CompilerService.triggerAsyncCompilation")
   internal fun compile(): CompilationResult {
      val compilationResult = this.compilerService.compile()
      logCompilationResult(compilationResult)
      this.compilerMessages = compilationResult.errors
      this.compilerErrorDiagnostics = compilationResult.messages

      return compilationResult
   }

   /**
    * publishes diagnostic messages (ie., the messages that appear in the "Problems" panel in VSCode)
    * out to the LanguageClient.
    *
    * Note: This is a destructive operation - any existing messages are replaced.
    */
   private fun publishDiagnosticMessages(messages: List<Pair<String, List<Diagnostic>>>) {
      val diagnosticMessages = messages
         // Only include paths with messages.
         // Given publishing diagnostics overwrites previous state,
         // by excluding those without messages, it removes the entry from the UI
         .filter { it.second.isNotEmpty() }
         .map { (uri, diagnostics) ->
         val filePath = SourceNames.normalize(uri)
         PublishDiagnosticsParams(filePath, diagnostics)
      }

      clearErrors()
      this.displayedMessages = diagnosticMessages

      diagnosticMessages.forEach {
         client.publishDiagnostics(it)
      }
   }

   private fun publishDiagnosticMessages() {
      val allKeys = compilerErrorDiagnostics.keys + linterDiagnostics.keys + taxiConfDiagnostics.keys
      val diagnosticMessages = allKeys.map { uri ->
         val normalisedUrl = SourceNames.normalize(uri)
         normalisedUrl to (compilerErrorDiagnostics.getOrDefault(
            normalisedUrl,
            emptyList()
         ) + linterDiagnostics.getOrDefault(normalisedUrl, emptyList())
           + taxiConfDiagnostics.getOrDefault(normalisedUrl, emptyList()))
      };
      publishDiagnosticMessages(diagnosticMessages)

   }

   private fun clearErrors() {
      if (connected) {
         // Non-performant - we're destroying the entire set of warnings for each compilation pass
         // (which in practice, is each keypress)
         this.displayedMessages.forEach { oldErrorMessage ->
            client.publishDiagnostics(PublishDiagnosticsParams(oldErrorMessage.uri, emptyList()))
         }
         this.displayedMessages = emptyList()
      }
   }

   override fun connect(client: LanguageClient) {
      this.client = client
      connected = true
      progressUpdatesService = ProgressUpdatesService(client)
   }

   fun initialize(params: InitializeParams, workspaceSourceService: WorkspaceSourceService) {
      this.rootUri = params.rootUri
      this.initializeParams = params

      initialized = true

      initializeCompilerService(workspaceSourceService)
   }

   private fun initializeCompilerService(workspaceSourceService: WorkspaceSourceService) {
      try {
         this.compilerService.initialize(workspaceSourceService)
      } catch (e: MalformedTaxiConfFileException) {
         // We've already logged the errors to the client, but can't compile.
         return
      }

      compilerService.triggerAsyncCompilation(CompilationTrigger(null))
   }

   private fun logCompilationResult(result: DiagnosticMessagesWrapper) {
      client.logMessage(
         MessageParams(
            MessageType.Info,
            "Compiled ${result.countOfSources} sources in ${result.duration.toMillis()}ms"
         )
      )
   }
}
