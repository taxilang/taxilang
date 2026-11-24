package lang.taxi.lsp.hover

import lang.taxi.TaxiDocument
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.findNamespace
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.engine.providers.intentSignature
import lang.taxi.lsp.completion.engine.providers.relationshipSignature
import lang.taxi.lsp.completion.normalizedUriPath
import lang.taxi.lsp.utils.lookupIntentOrRelationshipName
import lang.taxi.ontology.Intent
import lang.taxi.ontology.Relationship
import lang.taxi.searchUpForRule
import lang.taxi.types.*
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.MarkupContent
import java.util.concurrent.CompletableFuture

class HoverService {
   fun hover(
      compilationResult: CompilationResult,
      lastSuccessfulCompilationResult: CompilationResult?,
      params: HoverParams
   ): CompletableFuture<Hover> {
      val context = compilationResult.compiler.contextAt(
         params.position.line,
         params.position.character,
         params.textDocument.normalizedUriPath()
      )
      val taxiDocument = listOfNotNull(
         lastSuccessfulCompilationResult?.document,
         compilationResult.document
      ).firstOrNull()
      val compiler = compilationResult.compiler

      // Intents and relationships are named where types are, so check for them before looking up a type
      fun resolveName(reference: TypeReferenceContext): QualifiedName =
         taxiDocument?.let { compiler.lookupIntentOrRelationshipName(reference, it) }
            ?: compiler.lookupTypeByName(reference)

      val qualifiedName = when (context) {
         is TaxiParser.TypeReferenceContext -> resolveName(context)
         is TaxiParser.ListOfInheritedTypesContext -> resolveName(context.typeReference(0))

         is TaxiParser.IdentifierContext -> {
            // A relationship's own name.  Searching up from here would find the concept it starts from instead.
            if (context.parent is TaxiParser.RelationshipDeclarationContext) {
               QualifiedName(context.findNamespace(), context.text)
            } else {
               // WE could be a field in a model
               context.searchUpForRule<TypeReferenceContext>()?.let { typeReference -> resolveName(typeReference) }
               // ... or we could be a model definition, in which case resolve the name from he identifier
                  ?: QualifiedName(context.findNamespace(), context.text)
            }
         }

         else -> null
      }

      val content = qualifiedName?.let { name -> taxiDocument?.let { getDocumentation(name.fullyQualifiedName, it) } }
      val hover = if (content != null) {
         Hover(content)
      } else {
         Hover(emptyList())
      }
      return CompletableFuture.completedFuture(hover)
   }

   private fun getDocumentation(qualifiedName: String, taxiDocument: TaxiDocument): MarkupContent? {
      return when {
         taxiDocument.containsType(qualifiedName) -> generateDocumentation(taxiDocument.type(qualifiedName))
         taxiDocument.containsIntent(qualifiedName) -> generateDocumentation(taxiDocument.intent(qualifiedName))
         taxiDocument.containsRelationship(qualifiedName) -> generateDocumentation(taxiDocument.relationship(qualifiedName))
         else -> null
      }
   }

   private fun generateDocumentation(intent: Intent): MarkupContent =
      generateDocumentation("intent", intent, intentSignature(intent))

   private fun generateDocumentation(relationship: Relationship): MarkupContent =
      generateDocumentation("relationship", relationship, relationshipSignature(relationship))

   /**
    * Docs for something that isn't a type: its signature, its type doc, and where it's declared
    */
   private fun <T> generateDocumentation(label: String, token: T, signature: String): MarkupContent
      where T : ImportableToken, T : Documented {
      val docs = """
## $label ${token.toQualifiedName().typeName}

`${token.qualifiedName}`

```
$signature
```

${typeDocSection(token.typeDoc)}

${getSource(token)}
        """.trim()
      return MarkupContent("markdown", docs)
   }

   private fun typeDocSection(typeDoc: String?): String = if (!typeDoc.isNullOrBlank()) {
      "\n\n---\n\n" + typeDoc.trim() + "\n\n---\n\n"
   } else {
      ""
   }

   private fun generateDocumentation(type: Type): MarkupContent {
      val typeLabel = when (type) {
         is EnumType -> "enum"
         is Concept -> "concept"
         is ObjectType -> {
            if (type.fields.isNotEmpty()) {
               "model"
            } else {
               "type"
            }
         }

         else -> "type"
      }
      val docs = """
## $typeLabel ${type.toQualifiedName().typeName}

`${type.qualifiedName}`
${getInheritanceDocs(type)}

${typeDocSection(type.typeDoc)}

${getSource(type)}
        """.trim()
      return MarkupContent("markdown", docs)
   }

   private fun getSource(token: Compiled): String {
      val src = token.compilationUnits.joinToString("\n---\n") {
         """```
// Defined at ${it.source.sourceName}:

${it.source.content}
```            """.trim()
      }
      return """### Source

$src
       """.trimMargin()
   }

   private fun getInheritanceDocs(type: Type): String {
      return if (!type.inheritsFromPrimitive && type.inheritsFrom.isEmpty()) {
         ""
      } else {
         """### Inheritance

${type.getInheritanceGraph().joinToString("\n") { " * ${it.qualifiedName}" }}
          """

      }
   }

}
