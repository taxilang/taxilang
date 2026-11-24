package lang.taxi.lsp

import lang.taxi.TaxiParser
import lang.taxi.lsp.gotoDefinition.toLocation
import lang.taxi.toCompilationUnit
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.WorkspaceService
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
      // Reload sources if a new file was added or deleted.  Changes are handled in the compiler service
      val reloadSources = params.changes.any { fileEvent ->
         fileEvent.type == FileChangeType.Created || fileEvent.type == FileChangeType.Deleted
      }
      if (reloadSources) {
         compilerService.reloadSourcesAndTriggerCompilation()
      }
      receivedEvents.add(params)
   }

   override fun didChangeConfiguration(params: DidChangeConfigurationParams) {
      receivedEvents.add(params)
   }

   override fun didChangeWorkspaceFolders(params: DidChangeWorkspaceFoldersParams) {
      receivedEvents.add(params)
   }

   fun initialize(params: InitializeParams) {
   }

}
