package lang.taxi.lsp.gotoDefinition

import lang.taxi.Compiler
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.IdentifierContext
import lang.taxi.TaxiParser.QualifiedNameContext
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.normalizedUriPath
import lang.taxi.lsp.utils.compiledPolicyTarget
import lang.taxi.lsp.utils.enclosingPolicyTarget
import lang.taxi.policies.PolicyTarget
import lang.taxi.lsp.utils.lookupIntentOrRelationshipName
import lang.taxi.lsp.utils.lookupNarrowedRelationshipName
import lang.taxi.lsp.utils.narrowedTo
import lang.taxi.types.CompilationUnit
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.*
import org.eclipse.lsp4j.jsonrpc.messages.Either
import java.util.concurrent.CompletableFuture

class GotoDefinitionService(private val typeCompletionBuilder: TypeCompletionBuilder) {

   fun definition(
      compilationResult: CompilationResult,
      params: DefinitionParams
   ): CompletableFuture<Either<MutableList<out Location>, MutableList<out LocationLink>>> {
      val compiler = compilationResult.compiler
      val context =
         getRuleContext(compiler, params)
      val compilationUnit = policyTargetDeclaration(compilationResult, context) ?: when (context) {
         is TaxiParser.FieldTypeDeclarationContext -> compiler.getDeclarationSource(context.typeExpression().nullableTypeReference().typeReference())
         is QualifiedNameContext -> {
            val parent = context.parent
            when (parent) {
               is TypeReferenceContext -> declarationSource(compilationResult, parent)
               // The relationship that a concept narrows, eg: `fbc.hasIssuer` in `fbc.hasIssuer -> BondIssuer`
               is TaxiParser.ConceptMemberContext -> narrowedRelationshipSource(compilationResult, parent)
               else -> null
            }
         }
         is TaxiParser.TypeReferenceContext -> declarationSource(compilationResult, context)
         // The relationship that a concept narrows, eg: `hasIssuer` in `hasIssuer -> BondIssuer`
         is TaxiParser.ConceptMemberContext -> narrowedRelationshipSource(compilationResult, context)
         is TaxiParser.ListOfInheritedTypesContext -> {
            // TODO  : For now, let's just use the first type. Not sure we support a list of types here.
            val inheritedType = context.typeReference().first()
            compiler.getDeclarationSource(inheritedType)
         }

         is TaxiParser.EnumInheritedTypeContext -> {
            val inheritedType = context.typeReference()
            compiler.getDeclarationSource(inheritedType)
         }
         is TaxiParser.EnumSynonymSingleDeclarationContext -> {
            // Drop off the value within the enum for now, we'll navigate to the enum class, but not
            // the value within it.
            val enumName = context.text.split(".").dropLast(1).joinToString(".")
            compiler.getDeclarationSource(enumName, context)
         }

         else -> null
      }
      val location = if (compilationUnit != null) {
         listOf(compilationUnit.toLocation())
      } else {
         emptyList()
      }.toMutableList()
      val either = Either.forLeft<MutableList<out Location>, MutableList<out LocationLink>>(location)
      return CompletableFuture.completedFuture(either)
   }

   /**
    * Where the service, member or intent named in a policy target is declared. For example, in
    * `against PaymentService::transfer`, `PaymentService` goes to the service, and `transfer` to the operation.
    *
    * Returns null for a type target (which the type lookups handle), or when the policy did not compile.
    */
   private fun policyTargetDeclaration(compilationResult: CompilationResult, context: ParserRuleContext?): CompilationUnit? {
      val policyTarget = enclosingPolicyTarget(context) ?: return null
      val declaration = policyTarget.parent as? TaxiParser.PolicyDeclarationContext ?: return null
      return when (val target = compiledPolicyTarget(declaration, listOfNotNull(compilationResult.document))) {
         is PolicyTarget.ServiceTarget -> target.service.compilationUnits.firstOrNull()
         // The member name sits directly in the policy target. The service name sits in a qualified name below it.
         is PolicyTarget.MemberTarget -> if (context === policyTarget) {
            target.member.compilationUnits.firstOrNull()
         } else {
            target.service.compilationUnits.firstOrNull()
         }

         is PolicyTarget.IntentTarget -> target.intent.compilationUnits.firstOrNull()
         is PolicyTarget.TypeTarget, null -> null
      }
   }

   /**
    * Where the type, intent or relationship named by [reference] is declared.
    */
   private fun narrowedRelationshipSource(compilationResult: CompilationResult, member: TaxiParser.ConceptMemberContext): CompilationUnit? {
      return compilationResult.document?.let { document ->
         compilationResult.compiler.lookupNarrowedRelationshipName(member, document)
            ?.let { name -> document.relationship(name.fullyQualifiedName).compilationUnits.firstOrNull() }
      }
   }

   private fun declarationSource(compilationResult: CompilationResult, reference: TypeReferenceContext): CompilationUnit? {
      val compiler = compilationResult.compiler
      return compiler.getDeclarationSource(reference)
         ?: compilationResult.document?.let { document ->
            compiler.lookupIntentOrRelationshipName(reference, document)
               ?.let { name -> document.importableToken(name.fullyQualifiedName).compilationUnits.firstOrNull() }
         }
   }

   private fun getRuleContext(
      compiler: Compiler,
      params: DefinitionParams
   ): ParserRuleContext? {
      val context =
         compiler.contextAt(params.position.line, params.position.character, params.textDocument.normalizedUriPath())
            ?.narrowedTo(params.position)
      return if (context is IdentifierContext) {
         // Go one-up to see what type of identitifer we're building
         context.parent as ParserRuleContext?
      } else {
         context
      }

   }

}


fun CompilationUnit.toLocation(): Location {
   val position = Position(this.location.line - 1, this.location.char)
   return Location(this.source.normalizedSourceName, Range(position, position))
}
