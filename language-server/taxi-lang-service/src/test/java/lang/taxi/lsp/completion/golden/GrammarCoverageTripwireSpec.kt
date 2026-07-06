package lang.taxi.lsp.completion.golden

import io.kotest.core.spec.style.DescribeSpec
import lang.taxi.TaxiParser
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionProviderRegistry
import org.antlr.v4.runtime.ParserRuleContext

/**
 * Grammar-evolution tripwire.
 *
 * ANTLR generates one nested `*Context` class per grammar rule. This test reflects over every one
 * of them and asserts that each is accounted for in EXACTLY one of two lists:
 *
 *  - [HANDLED]         - context types a completion provider actively handles (derived from the
 *                        default registry's attachment points).
 *  - [KNOWN_UNHANDLED] - every other rule, which inherits its parent's completion behaviour and has
 *                        no bespoke provider.
 *
 * ## The contract
 * Adding a grammar rule generates a new `*Context` class, which is in neither list, so this test
 * fails until the author either:
 *   (a) makes a completion provider handle it (register it against a provider's `attachmentPoints`),
 *       which moves it into [HANDLED]; then removes it from [KNOWN_UNHANDLED]; or
 *   (b) adds it to [KNOWN_UNHANDLED], accepting that it inherits its parent's completion behaviour
 *       (graceful degradation) and needs no bespoke provider.
 *
 * An entry is removed from [KNOWN_UNHANDLED] only when a rule gains bespoke support (moving to
 * [HANDLED]). Because the LSP lives in the same repo as the grammar, this runs on every grammar PR.
 *
 * Class references (`::class.java`) are used deliberately: a rule rename or removal breaks
 * compilation here (loud, at build time), and a rule addition fails this test at runtime - never a
 * silent drift into strings.
 */
class GrammarCoverageTripwireSpec : DescribeSpec({

   describe("grammar-evolution tripwire") {

      it("every TaxiParser rule-context class is either HANDLED or KNOWN_UNHANDLED") {
         val all = allParserRuleContexts()

         val handled = HANDLED
         val knownUnhandled = KNOWN_UNHANDLED

         // 1. HANDLED and KNOWN_UNHANDLED must be disjoint - a class cannot be both.
         val overlap = handled.intersect(knownUnhandled)
         if (overlap.isNotEmpty()) {
            throw AssertionError(
               "These context classes appear in BOTH HANDLED and KNOWN_UNHANDLED (they must be in exactly one):\n" +
                  overlap.joinToString("\n") { "  - ${it.simpleName}" }
            )
         }

         // 2. Nothing in the lists should be stale (a class that is no longer a parser rule context).
         //    Renames/removals normally break compilation above; this guards reflection edge cases.
         val stale = (handled + knownUnhandled) - all
         if (stale.isNotEmpty()) {
            throw AssertionError(
               "These listed classes are no longer TaxiParser rule-context classes - remove them:\n" +
                  stale.joinToString("\n") { "  - ${it.simpleName}" }
            )
         }

         // 3. The core assertion: no context class is unaccounted for.
         val unaccounted = all - handled - knownUnhandled
         if (unaccounted.isNotEmpty()) {
            throw AssertionError(
               buildString {
                  appendLine("The Taxi grammar has ${unaccounted.size} rule-context class(es) that the language")
                  appendLine("server has never heard about. This almost certainly means the grammar gained a rule")
                  appendLine("and nothing taught completion about it.")
                  appendLine()
                  appendLine("For each class below, EITHER:")
                  appendLine("  (a) make a completion provider handle it and add it to HANDLED, OR")
                  appendLine("  (b) consciously append it to KNOWN_UNHANDLED (it will inherit its parent's behaviour).")
                  appendLine()
                  appendLine("Unaccounted-for context classes:")
                  unaccounted.sortedBy { it.simpleName }.forEach { appendLine("  - TaxiParser.${it.simpleName}") }
               }
            )
         }
      }
   }
}) {
   companion object {
      /**
       * Reflects over the generated parser and returns every nested rule-context class.
       * (ANTLR emits one `*Context` per rule, all direct nested classes extending ParserRuleContext.)
       */
      fun allParserRuleContexts(): Set<Class<*>> =
         TaxiParser::class.java.declaredClasses
            .filter { ParserRuleContext::class.java.isAssignableFrom(it) && it != ParserRuleContext::class.java }
            .toSet()

      /**
       * The set of context classes a completion provider handles, derived directly from the default
       * registry's attachment points. Adding a provider that claims a new `*Context` class moves that
       * class into HANDLED automatically; the tripwire then requires it to be removed from
       * [KNOWN_UNHANDLED].
       */
      private fun handledContextClasses(): Set<Class<out ParserRuleContext>> =
         CompletionProviderRegistry.default(TypeCompletionBuilder()).attachmentPoints

      val HANDLED: Set<Class<*>> = handledContextClasses()

      /**
       * Every rule-context class with no bespoke completion provider. Each inherits its parent's
       * completion behaviour (graceful degradation). An entry is removed only when the rule gains a
       * provider and moves to HANDLED.
       */
      val KNOWN_UNHANDLED: Set<Class<*>> = setOf(
         TaxiParser.AccessorContext::class.java,
         TaxiParser.AliasedTypeContext::class.java,
         TaxiParser.AnnotationContext::class.java,
         TaxiParser.AnnotationTypeBodyContext::class.java,
         TaxiParser.AnnotationTypeDeclarationContext::class.java,
         TaxiParser.AnonymousQueryContext::class.java,
         TaxiParser.AnonymousTypeDefinitionContext::class.java,
         TaxiParser.ArgumentContext::class.java,
         TaxiParser.ArgumentListContext::class.java,
         TaxiParser.ByFieldSourceExpressionContext::class.java,
         TaxiParser.CaseDeclarationMatchExpressionContext::class.java,
         TaxiParser.CaseFieldAssigningDeclarationContext::class.java,
         TaxiParser.CaseFieldDestructuredAssignmentContext::class.java,
         TaxiParser.CastExpressionContext::class.java,
         TaxiParser.ColumnDefinitionContext::class.java,
         TaxiParser.ColumnIndexContext::class.java,
         TaxiParser.Comp_operatorContext::class.java,
         TaxiParser.ConsumesBodyContext::class.java,
         TaxiParser.DefaultKeywordContext::class.java,
         TaxiParser.DocumentContext::class.java,
         TaxiParser.ElementValuePairsContext::class.java,
         TaxiParser.EnumConstantExtensionContext::class.java,
         TaxiParser.EnumConstantExtensionsContext::class.java,
         TaxiParser.EnumConstantsContext::class.java,
         TaxiParser.EnumDeclarationContext::class.java,
         TaxiParser.EnumExtensionDeclarationContext::class.java,
         TaxiParser.EnumInheritedTypeContext::class.java,
         TaxiParser.EnumSynonymDeclarationListContext::class.java,
         TaxiParser.EnumValueContext::class.java,
         TaxiParser.ExpressionContext::class.java,
         TaxiParser.ExpressionGroupContext::class.java,
         TaxiParser.ExpressionInputContext::class.java,
         TaxiParser.ExpressionInputsContext::class.java,
         TaxiParser.ExpressionTypeDeclarationContext::class.java,
         TaxiParser.FactContext::class.java,
         TaxiParser.FactDeclarationContext::class.java,
         TaxiParser.FactListContext::class.java,
         TaxiParser.FieldModifierContext::class.java,
         TaxiParser.FieldReferenceSelectorContext::class.java,
         TaxiParser.FilterCapabilityContext::class.java,
         TaxiParser.FindDirectiveContext::class.java,
         TaxiParser.FunctionCallContext::class.java,
         TaxiParser.FunctionDeclarationContext::class.java,
         TaxiParser.FunctionExpressionContext::class.java,
         TaxiParser.FunctionModifiersContext::class.java,
         TaxiParser.GivenBlockContext::class.java,
         TaxiParser.ImportDeclarationContext::class.java,
         TaxiParser.InlineAnonynousTypeContext::class.java,
         TaxiParser.InlineInheritedTypeContext::class.java,
         TaxiParser.IntersectionTypeContext::class.java,
         TaxiParser.JsonPathAccessorDeclarationContext::class.java,
         TaxiParser.LambdaSignatureContext::class.java,
         TaxiParser.LenientKeywordContext::class.java,
         TaxiParser.LineageBodyContext::class.java,
         TaxiParser.LineageBodyMemberContext::class.java,
         TaxiParser.LineageDeclarationContext::class.java,
         TaxiParser.LiteralContext::class.java,
         TaxiParser.MemberReferenceContext::class.java,
         TaxiParser.MethodCallContext::class.java,
         TaxiParser.MutationContext::class.java,
         TaxiParser.NamedQueryContext::class.java,
         TaxiParser.NamespaceBlockContext::class.java,
         TaxiParser.NamespaceBodyContext::class.java,
         TaxiParser.NamespaceDeclarationContext::class.java,
         TaxiParser.NegatedContext::class.java,
         TaxiParser.NullableTypeReferenceContext::class.java,
         TaxiParser.ObjectFieldContext::class.java,
         TaxiParser.ObjectValueContext::class.java,
         TaxiParser.OperationInvocationContext::class.java,
         TaxiParser.OperationParameterContext::class.java,
         TaxiParser.OperationParameterListContext::class.java,
         TaxiParser.OperationReturnTypeContext::class.java,
         TaxiParser.OperationReturnValueOriginExpressionContext::class.java,
         TaxiParser.OperationScopeContext::class.java,
         TaxiParser.OperationSignatureContext::class.java,
         TaxiParser.ParameterDefaultValueContext::class.java,
         TaxiParser.ParameterNameContext::class.java,
         TaxiParser.PartialModelDeclarationContext::class.java,
         TaxiParser.PolicyDeclarationContext::class.java,
         TaxiParser.PolicyRuleSetContext::class.java,
         TaxiParser.PolicyScopeContext::class.java,
         TaxiParser.PropertyFieldNameQualifierContext::class.java,
         TaxiParser.QueryBodyContext::class.java,
         TaxiParser.QueryContext::class.java,
         TaxiParser.QueryDirectiveContext::class.java,
         TaxiParser.QueryFilterCapabilityContext::class.java,
         TaxiParser.QueryGrammarNameContext::class.java,
         TaxiParser.QueryInputExpressionGroupContext::class.java,
         TaxiParser.QueryNameContext::class.java,
         TaxiParser.QueryOperationCapabilitiesContext::class.java,
         TaxiParser.QueryOperationCapabilityContext::class.java,
         TaxiParser.QueryOperationDeclarationContext::class.java,
         TaxiParser.QueryOrMutationContext::class.java,
         TaxiParser.QueryParamContext::class.java,
         TaxiParser.QueryParametersContext::class.java,
         TaxiParser.QueryParamListContext::class.java,
         TaxiParser.ServiceBodyContext::class.java,
         TaxiParser.ServiceBodyMemberContext::class.java,
         TaxiParser.ServiceDeclarationContext::class.java,
         TaxiParser.ServiceOperationDeclarationContext::class.java,
         TaxiParser.ServiceOrMemberReferenceContext::class.java,
         TaxiParser.ServiceOrMemberReferenceListContext::class.java,
         TaxiParser.ServiceRestrictionsContext::class.java,
         TaxiParser.SpreadOperatorDeclarationContext::class.java,
         TaxiParser.StoresBodyContext::class.java,
         TaxiParser.StreamDeclarationContext::class.java,
         TaxiParser.TableDeclarationContext::class.java,
         TaxiParser.ToplevelObjectContext::class.java,
         TaxiParser.TypeAliasDeclarationContext::class.java,
         TaxiParser.TypeAliasExtensionDeclarationContext::class.java,
         TaxiParser.TypeArgumentsContext::class.java,
         TaxiParser.TypeDeclarationContext::class.java,
         TaxiParser.TypeDocContext::class.java,
         TaxiParser.TypeExtensionBodyContext::class.java,
         TaxiParser.TypeExtensionDeclarationContext::class.java,
         TaxiParser.TypeExtensionFieldDeclarationContext::class.java,
         TaxiParser.TypeExtensionFieldTypeRefinementContext::class.java,
         TaxiParser.TypeExtensionMemberDeclarationContext::class.java,
         TaxiParser.TypeKindContext::class.java,
         TaxiParser.TypeModifierContext::class.java,
         TaxiParser.TypeProjectionContext::class.java,
         TaxiParser.TypeReferenceSelectorContext::class.java,
         TaxiParser.UnionTypeContext::class.java,
         TaxiParser.VarargMarkerContext::class.java,
         TaxiParser.VariableNameContext::class.java,
         TaxiParser.WhenBlockContext::class.java,
         TaxiParser.WhenCaseDeclarationContext::class.java,
         TaxiParser.XpathAccessorDeclarationContext::class.java,
      )
   }
}
