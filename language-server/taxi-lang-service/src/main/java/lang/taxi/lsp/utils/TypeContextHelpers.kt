package lang.taxi.lsp.utils

import lang.taxi.AmbiguousNameException
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.*
import lang.taxi.UndefinedSymbolException
import lang.taxi.compiler.SymbolKind
import lang.taxi.searchUpForRule
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import org.antlr.v4.runtime.ParserRuleContext
import java.lang.Exception

fun QualifiedName.isPrimitiveType(): Boolean {
   return PrimitiveType.isPrimitiveType(this.fullyQualifiedName)
}

fun isFieldDeclaration(context: ParserRuleContext?): Boolean {
   return getFieldDeclaration(context) != null
}

fun getFieldDeclaration(context: ParserRuleContext?): TaxiParser.FieldTypeDeclarationContext? {
   return context?.searchUpForRule()
}

fun getFieldType(context: ParserRuleContext, compiler: Compiler): QualifiedName? {
   val typeContext = try {
      when (context) {
         // The cursor is on the field name
         is TaxiParser.IdentifierContext,
         is ColumnDefinitionContext,
         is ParameterConstraintContext, // when we're building an expression on a field
         is ScalarAccessorExpressionContext, // when we're building an expression on a field
         is ColumnIndexContext -> {
            // When we're defining types
            context.searchUpForRule<TaxiParser.FieldDeclarationContext>()?.fieldTypeDeclaration()?.typeExpression()?.nullableTypeReference()
               ?.typeReference()
            // when we're writing a query in a find<> block
               ?: context.searchUpForRule<TypeReferenceContext>()

         }

         is ArrayMarkerContext -> context.searchUpForRule<TypeReferenceContext>()!!
         else -> return null
      }
   } catch (e:AmbiguousNameException) {
      return null
   } catch (e: UndefinedSymbolException) {
      return null
   }
   return typeContext?.let { compiler.lookupTypeByName(it) }
}

/**
 * Intents and relationships aren't types, but their names are written where a type name would be -
 * eg: `call Purchase`, `satisfies worksFor` and `worksFor::LegalEntityName`.
 *
 * Returns the qualified name of the intent or relationship that [reference] names,
 * or null if it names neither.
 */
fun Compiler.lookupIntentOrRelationshipName(reference: TypeReferenceContext, document: TaxiDocument): QualifiedName? {
   val name = reference.qualifiedName().text
   val intentName = lookupSymbolByName(name, reference, SymbolKind.INTENT).getOrNull()
      ?.takeIf { document.containsIntent(it) }
   val relationshipName = lookupSymbolByName(name, reference, SymbolKind.RELATIONSHIP).getOrNull()
      ?.takeIf { document.containsRelationship(it) }
   return (intentName ?: relationshipName)?.let { QualifiedName.from(it) }
}

/**
 * The qualified name of the relationship that a concept narrows - eg: `hasIssuer` in `hasIssuer -> BondIssuer`,
 * or `fbc.hasIssuer -> BondIssuer` - or null if [member] doesn't narrow a relationship, or the relationship isn't found.
 */
fun Compiler.lookupNarrowedRelationshipName(member: ConceptMemberContext, document: TaxiDocument): QualifiedName? {
   val name = member.qualifiedName() ?: return null
   return lookupSymbolByName(name.text, name, SymbolKind.RELATIONSHIP).getOrNull()
      ?.takeIf { document.containsRelationship(it) }
      ?.let { QualifiedName.from(it) }
}
