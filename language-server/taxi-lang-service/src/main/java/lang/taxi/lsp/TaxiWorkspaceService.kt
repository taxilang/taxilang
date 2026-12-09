package lang.taxi.lsp

import lang.taxi.TaxiParser
import lang.taxi.lsp.gotoDefinition.toLocation
import lang.taxi.toCompilationUnit
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.WorkspaceService
import java.net.URI
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.CompletableFuture

class TaxiWorkspaceService(private val compilerService: TaxiCompilerService) : WorkspaceService {
   private val receivedEvents = mutableListOf<Any>()

   override fun symbol(params: WorkspaceSymbolParams): CompletableFuture<Either<MutableList<out SymbolInformation>, MutableList<out WorkspaceSymbol>>> {
      val compiler = this.compilerService.lastCompilation()?.compiler
         ?: return CompletableFuture.completedFuture(Either.forLeft(mutableListOf()))
      val tokens = compiler.tokens
      val typeDeclarations = tokens.unparsedTypes.associate { (name, _, context) -> name to context }
      val typeSymbols = compiler.declaredTypeNames().mapNotNull { qualifiedName ->
         compiler.getDeclarationSource(qualifiedName)?.let { compilationUnit ->
            Triple(qualifiedName.fullyQualifiedName, symbolKindOf(typeDeclarations[qualifiedName.fullyQualifiedName]), compilationUnit)
         }
      }
      // Services, intents and relationships aren't types, so are listed separately
      val otherSymbols = (tokens.unparsedServices.map { (name, _, context) -> Triple(name, SymbolKind.Module, context) } +
         tokens.unparsedIntents.map { (name, _, context) -> Triple(name, SymbolKind.Function, context) } +
         tokens.unparsedRelationships.map { (name, _, context) -> Triple(name, SymbolKind.Property, context) })
         // While a declaration is being typed, its name can be missing - the parser fills in a placeholder
         .filterNot { (name, _, _) -> name.contains("<missing") }

      val symbols = (typeSymbols + otherSymbols.map { (name, kind, context) ->
         Triple(name, kind, declarationStart(context).toCompilationUnit())
      })
         .filter { (name, _, _) -> name.contains(params.query, ignoreCase = true) }
         .map { (name, kind, compilationUnit) -> SymbolInformation(name, kind, compilationUnit.toLocation()) }
      return CompletableFuture.completedFuture(Either.forLeft(symbols.toMutableList()))
   }

   private fun symbolKindOf(declaration: ParserRuleContext?): SymbolKind {
      return when (declaration) {
         is TaxiParser.ConceptDeclarationContext -> SymbolKind.Interface
         is TaxiParser.EnumDeclarationContext -> SymbolKind.Enum
         else -> SymbolKind.Class
      }
   }

   /**
    * Where a declaration starts, skipping any doc comment in front of it - the same place goto-definition goes to for a type.
    */
   private fun declarationStart(declaration: ParserRuleContext): ParserRuleContext {
      if (declaration.typeDocChild() == null) return declaration
      return declaration.children
         .filterIsInstance<ParserRuleContext>()
         .firstOrNull { it !is TaxiParser.TypeDocContext }
         ?: declaration
   }

   private fun ParserRuleContext.typeDocChild(): TaxiParser.TypeDocContext? =
      children?.filterIsInstance<TaxiParser.TypeDocContext>()?.firstOrNull()

   override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {
      val reloadSources = params.changes.any { fileEvent -> needsReload(fileEvent) }
      if (reloadSources) {
         compilerService.reloadSourcesAndTriggerCompilation()
      }
      receivedEvents.add(params)
   }

   /**
    * Adding or removing a `.taxi` file or a taxi.conf reloads the sources. Edits to them don't, as they reach
    * the compiler through the editor (didChange, and didSave for taxi.conf).
    * So does adding or removing a directory, as a client may report only the directory when one is added,
    * deleted or renamed. A deleted directory can't be looked at, so it's a path without a file extension,
    * or one holding known sources.
    * Any change to a file on disk that a project converts from another format (such as an OpenAPI spec),
    * or to its settings, reloads the sources, so that it's converted again.
    */
   private fun needsReload(fileEvent: FileEvent): Boolean {
      val addedOrRemoved = fileEvent.type == FileChangeType.Created || fileEvent.type == FileChangeType.Deleted
      val uri = URI.create(fileEvent.uri)
      val fileName = uri.path.orEmpty().substringAfterLast('/')
      return when {
         fileName.endsWith(".taxi") || fileName == "taxi.conf" -> addedOrRemoved
         addedOrRemoved && (!fileName.contains('.') || compilerService.hasSourcesUnder(uri) || isDirectory(uri)) -> true
         uri.scheme == "file" -> compilerService.isProjectInputFile(Paths.get(uri))
         else -> addedOrRemoved
      }
   }

   private fun isDirectory(uri: URI): Boolean = uri.scheme == "file" && Files.isDirectory(Paths.get(uri))

   override fun didChangeConfiguration(params: DidChangeConfigurationParams) {
      receivedEvents.add(params)
   }

   override fun didChangeWorkspaceFolders(params: DidChangeWorkspaceFoldersParams) {
      receivedEvents.add(params)
   }

   fun initialize(params: InitializeParams) {
   }

}
