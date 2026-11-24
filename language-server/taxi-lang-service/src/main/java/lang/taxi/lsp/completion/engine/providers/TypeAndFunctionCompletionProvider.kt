package lang.taxi.lsp.completion.engine.providers

import lang.taxi.lsp.completion.FunctionCompletionProvider
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * The catch-all for the generic positions (the field-declaration family, inherited-types list,
 * qualified-name and identifier handling): offers the full type list plus the stdlib function list.
 * It covers the [DEFAULT_GENERIC_CONTEXT_CLASSES] and stands down where a more specific provider owns
 * the caret (inside an annotation's parens, inside an import, in a collection-option sort-direction
 * slot, completing a `synonym of` target, at an `@` annotation-name slot, inside a service member
 * reference / `using` block, in a `query { }` directive body, after `against` in a policy, or inside a
 * concept or relationship declaration or after `::` on a concept or relationship), so its
 * broad type list does not drown those narrower answers.
 *
 * Function suggestions come from the current (possibly empty) document, so whether stdlib functions
 * appear depends on how much of the file compiled: a badly-broken source yields no document and hence
 * no functions, while a partially-compiled one includes them.
 */
class TypeAndFunctionCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   private val functionCompletionProvider = FunctionCompletionProvider()

   override val attachmentPoints: List<Class<out ParserRuleContext>> = DEFAULT_GENERIC_CONTEXT_CLASSES

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean {
      return !context.isInsideAnnotationParens(node) &&
         !context.isInsideImportStatement(node) &&
         !isCollectionSortDirectionSlot(context, node) &&
         !isEnumSynonymValueSlot(node) &&
         !context.isAnnotationNameSlot() &&
         !context.isServiceMemberReferenceSlot(node) &&
         !context.isInsideServiceRestrictions(node) &&
         !context.isQueryDirectiveBodySlot() &&
         !context.isMethodCallReceiverSlot(node) &&
         !context.isPolicyTargetSlot(node) &&
         !context.isOntologySlot(node)
   }

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      val typeCompletions = typeCompletionBuilder.getTypes(context.typeRepository, context.decorators)
      val functionCompletions =
         functionCompletionProvider.buildFunctions(context.compilationResult.documentOrEmpty, context.decorators)
      return typeCompletions + functionCompletions + satisfiesCompletions(context, node) + traversalCompletions(context, node)
   }

   /**
    * A field in a query's projection can follow a relationship, eg: `employer: LegalEntityName? = worksFor::LegalEntityName`,
    * so the relationships that can be followed are offered while the field's value is being typed.
    */
   private fun traversalCompletions(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      if (!node.isInsideFieldValue()) return emptyList()
      return context.relationshipsInProjectionScope(node).map { relationship ->
         typeCompletionBuilder.buildCompletionItem(relationship, relationship.toQualifiedName(), context.decorators)
      }
   }

   /**
    * A `satisfies` list can name intents (on an operation) and relationships (on a model or field),
    * as well as concepts.  Concepts are types, so they're already in the type list.
    */
   private fun satisfiesCompletions(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      if (!context.isInsideSatisfies(node)) return emptyList()
      val relationships = listOfNotNull(context.lastSuccessfulCompilation?.document, context.document)
         .flatMap { it.relationships }
         .distinctBy { it.qualifiedName }
      return (context.queryDataSource.intents() + relationships).map { token ->
         typeCompletionBuilder.buildCompletionItem(token, token.toQualifiedName(), context.decorators)
      }
   }
}
