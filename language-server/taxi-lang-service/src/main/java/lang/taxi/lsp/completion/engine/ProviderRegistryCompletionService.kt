package lang.taxi.lsp.completion.engine

import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.CompletionService
import lang.taxi.lsp.completion.DefaultTypeRepositoryProvider
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.TypeRepositoryProvider
import lang.taxi.utils.log
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.CompletionTriggerKind
import org.eclipse.lsp4j.jsonrpc.messages.Either
import java.util.concurrent.CompletableFuture

/**
 * The default [CompletionService]: a [CompletionRouter] over a [CompletionProviderRegistry].
 *
 * The registry is constructor-injected, so downstream consumers (e.g. Orbital) can append or replace
 * providers by passing their own registry - the OSS default is [CompletionProviderRegistry.default].
 *
 * The whole request is wrapped in catch-and-log: a failure never crashes the request, it degrades to
 * "no completions for this keystroke".
 */
class ProviderRegistryCompletionService(
   private val registry: CompletionProviderRegistry,
   typeCompletionBuilder: TypeCompletionBuilder,
   private val typeRepositoryProvider: TypeRepositoryProvider = DefaultTypeRepositoryProvider,
   /**
    * Where query-authoring completions source their services / operations / models. The OSS default
    * reads them from the compilation; downstream (e.g. Orbital) injects a `Schema`-backed factory
    * here to serve completions from the deployed schema instead. See [QueryCompletionDataSource].
    */
   private val queryDataSourceFactory: QueryCompletionDataSourceFactory = DefaultQueryCompletionDataSourceFactory,
) : CompletionService {

   private val router = CompletionRouter(registry, NoContextCompletionFallback(typeCompletionBuilder))

   /** Exposed so the grammar-coverage tripwire can derive HANDLED from the registered providers. */
   val attachmentPoints get() = registry.attachmentPoints

   override fun computeCompletions(
      compilationResult: CompilationResult,
      params: CompletionParams,
      lastSuccessfulCompilation: CompilationResult?
   ): CompletableFuture<Either<MutableList<CompletionItem>, CompletionList>> {
      val items = try {
         val (importDecorator, nodeAtCursor) = CompletionService.buildCompletionParams(params, compilationResult)
         val typeRepository = typeRepositoryProvider.getTypeRepository(compilationResult, lastSuccessfulCompilation)
         val context = CompletionContext(
            params = params,
            nodeAtCursor = nodeAtCursor,
            compilationResult = compilationResult,
            lastSuccessfulCompilation = lastSuccessfulCompilation,
            typeRepository = typeRepository,
            importDecorator = importDecorator,
            queryDataSource = queryDataSourceFactory.create(compilationResult, lastSuccessfulCompilation),
         )
         if (isSingleColonTrigger(context)) emptyList() else router.complete(context)
      } catch (e: Exception) {
         log().error("Completion request failed - returning no completions", e)
         emptyList()
      }
      return CompletableFuture.completedFuture(Either.forLeft(items.toMutableList()))
   }

   /**
    * `:` is a trigger character so that typing `MyService::` opens the member list straight away.
    * A single `:` (eg., `name :`, or a colon typed in a comment) should not pop up a list, so those
    * requests return nothing. Completions the user asks for explicitly are unaffected.
    */
   private fun isSingleColonTrigger(context: CompletionContext): Boolean {
      val completionContext = context.params.context ?: return false
      if (completionContext.triggerKind != CompletionTriggerKind.TriggerCharacter) return false
      if (completionContext.triggerCharacter != ":") return false
      return context.textBeforeCaret?.endsWith("::") != true
   }

   companion object {
      /**
       * The OSS default wiring - the new engine over the default provider registry. Downstream can
       * pass a [QueryCompletionDataSourceFactory] to back query completions with their own source
       * (e.g. Orbital's federated `Schema`) while keeping the OSS provider structure.
       */
      fun withDefaults(
         typeCompletionBuilder: TypeCompletionBuilder,
         queryDataSourceFactory: QueryCompletionDataSourceFactory = DefaultQueryCompletionDataSourceFactory,
      ): ProviderRegistryCompletionService =
         ProviderRegistryCompletionService(
            CompletionProviderRegistry.default(typeCompletionBuilder),
            typeCompletionBuilder,
            queryDataSourceFactory = queryDataSourceFactory,
         )
   }
}
