package lang.taxi.lsp.utils

import lang.taxi.TaxiDocument
import lang.taxi.TaxiParser
import lang.taxi.findNamespace
import lang.taxi.policies.PolicyTarget
import org.antlr.v4.runtime.ParserRuleContext

/**
 * The compiled target of the policy declared at [declaration], found by the policy's name in the
 * first of [documents] that contains it. Null when the policy did not compile.
 */
fun compiledPolicyTarget(
   declaration: TaxiParser.PolicyDeclarationContext,
   documents: List<TaxiDocument>
): PolicyTarget? {
   val name = declaration.identifier()?.text ?: return null
   val namespace = declaration.findNamespace()
   val qualifiedName = if (namespace.isBlank()) name else "$namespace.$name"
   return documents.firstNotNullOfOrNull { document ->
      document.policies.firstOrNull { it.qualifiedName == qualifiedName }?.target
   }
}

/** The policy target enclosing [node] (or [node] itself), or null if it isn't in a policy target. */
fun enclosingPolicyTarget(node: ParserRuleContext?): TaxiParser.PolicyTargetContext? {
   var current: ParserRuleContext? = node
   while (current != null) {
      if (current is TaxiParser.PolicyTargetContext) return current
      current = current.parent as? ParserRuleContext
   }
   return null
}
