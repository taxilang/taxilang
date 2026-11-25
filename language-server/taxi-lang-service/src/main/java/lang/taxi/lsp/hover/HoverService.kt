package lang.taxi.lsp.hover

import lang.taxi.TaxiDocument
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.findNamespace
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.engine.providers.intentSignature
import lang.taxi.lsp.completion.engine.providers.memberSignature
import lang.taxi.lsp.completion.engine.providers.relationshipSignature
import lang.taxi.lsp.completion.normalizedUriPath
import lang.taxi.lsp.utils.lookupIntentOrRelationshipName
import lang.taxi.lsp.utils.lookupNarrowedRelationshipName
import lang.taxi.lsp.utils.narrowedTo
import lang.taxi.ontology.Intent
import lang.taxi.ontology.Relationship
import lang.taxi.searchUpForRule
import lang.taxi.services.Operation
import lang.taxi.services.OperationScope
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
      )?.narrowedTo(params.position)
      val taxiDocument = listOfNotNull(
         lastSuccessfulCompilationResult?.document,
         compilationResult.document
      ).firstOrNull()
      val compiler = compilationResult.compiler

      // Intents and relationships are named where types are, so check for them before looking up a type
      fun resolveName(reference: TypeReferenceContext): QualifiedName =
         taxiDocument?.let { compiler.lookupIntentOrRelationshipName(reference, it) }
            ?: compiler.lookupTypeByName(reference)

      // An operation's own name.  Operations aren't named like types, so they're documented separately.
      val operation = (context as? TaxiParser.IdentifierContext)?.let { identifier ->
         taxiDocument?.let { operationNamedBy(identifier, it) }
      }

      val qualifiedName = when (context) {
         is TaxiParser.TypeReferenceContext -> resolveName(context)
         is TaxiParser.ListOfInheritedTypesContext -> resolveName(context.typeReference(0))
         // The relationship that a concept narrows, eg: `hasIssuer -> BondIssuer`
         is TaxiParser.ConceptMemberContext -> taxiDocument?.let { compiler.lookupNarrowedRelationshipName(context, it) }

         is TaxiParser.IdentifierContext -> {
            val parent = context.parent
            when {
               // A relationship's own name.  Searching up from here would find the concept it starts from instead.
               parent is TaxiParser.RelationshipDeclarationContext -> QualifiedName(context.findNamespace(), context.text)
               // The relationship that a concept narrows, eg: `hasIssuer` in `hasIssuer -> BondIssuer`
               parent is TaxiParser.QualifiedNameContext && parent.parent is TaxiParser.ConceptMemberContext ->
                  taxiDocument?.let { compiler.lookupNarrowedRelationshipName(parent.parent as TaxiParser.ConceptMemberContext, it) }
               else -> {
                  // WE could be a field in a model
                  context.searchUpForRule<TypeReferenceContext>()?.let { typeReference -> resolveName(typeReference) }
                  // ... or we could be a model definition, in which case resolve the name from he identifier
                     ?: QualifiedName(context.findNamespace(), context.text)
               }
            }
         }

         else -> null
      }

      val content = if (operation != null) {
         generateDocumentation(operation)
      } else {
         qualifiedName?.let { name -> taxiDocument?.let { getDocumentation(name.fullyQualifiedName, it) } }
      }
      val hover = if (content != null) {
         Hover(content)
      } else {
         Hover(emptyList())
      }
      return CompletableFuture.completedFuture(hover)
   }

   private fun getDocumentation(qualifiedName: String, taxiDocument: TaxiDocument): MarkupContent? {
      return when {
         taxiDocument.containsType(qualifiedName) -> generateDocumentation(taxiDocument.type(qualifiedName), taxiDocument)
         taxiDocument.containsIntent(qualifiedName) -> generateDocumentation(taxiDocument.intent(qualifiedName))
         taxiDocument.containsRelationship(qualifiedName) -> generateDocumentation(taxiDocument.relationship(qualifiedName))
         else -> null
      }
   }

   /**
    * The operation that [identifier] names, when it's the name in an operation's declaration in a service.
    */
   private fun operationNamedBy(identifier: TaxiParser.IdentifierContext, taxiDocument: TaxiDocument): Operation? {
      val signature = identifier.parent as? TaxiParser.OperationSignatureContext ?: return null
      if (signature.parent !is TaxiParser.ServiceOperationDeclarationContext) return null
      val serviceDeclaration = signature.searchUpForRule<TaxiParser.ServiceDeclarationContext>() ?: return null
      val serviceName = QualifiedName(serviceDeclaration.findNamespace(), serviceDeclaration.identifier().text).fullyQualifiedName
      if (!taxiDocument.containsService(serviceName)) return null
      val service = taxiDocument.service(serviceName)
      return if (service.containsOperation(identifier.text)) service.operation(identifier.text) else null
   }

   private fun generateDocumentation(operation: Operation): MarkupContent {
      val scope = if (operation.scope == OperationScope.MUTATION) "${operation.scope.token} " else ""
      val docs = """
## operation ${operation.name}

```
${scope}operation ${memberSignature(operation)}
```

${typeDocSection(operation.typeDoc)}

${listSection("Satisfies", operation.satisfiedIntents.map { it.qualifiedName })}

${getSource(operation)}
        """.trim()
      return MarkupContent("markdown", docs)
   }

   /** A heading, followed by a bulleted list of [items].  Empty when there are no items. */
   private fun listSection(heading: String, items: List<String>): String = if (items.isEmpty()) {
      ""
   } else {
      "### $heading\n\n" + items.joinToString("\n") { " * $it" }
   }

   /**
    * What a concept or a model means in the ontology:
    * - for a concept, its members (including the ones it inherits) and the relationships it takes part in.
    * - for a model, the concepts and relationships it declares that it satisfies.
    */
   private fun ontologyDocs(type: Type, taxiDocument: TaxiDocument): String {
      return when (type) {
         is Concept -> {
            val satisfaction = taxiDocument.satisfaction
            val members = satisfaction.effectiveMembers(type).members.map { it.cardinality.describe(it.type) }
            val relationships = taxiDocument.relationships
               .filter { relationship -> satisfaction.takesPart(type, relationship) }
               .map { relationship ->
                  val signature = satisfaction.effectiveSignature(relationship, listOf(type))
                  val source = relationship.source ?: type
                  val target = if (signature.targets.isEmpty()) "" else " -> $signature"
                  "${relationship.toQualifiedName().typeName}: ${source.toQualifiedName().shortDisplayName}$target"
               }
            listOf(listSection("Members", members), listSection("Relationships", relationships))
               .filter { it.isNotEmpty() }
               .joinToString("\n\n")
         }

         is ObjectType -> listSection("Satisfies", type.declaredSatisfies.map { it.qualifiedName })
         else -> ""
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

   private fun generateDocumentation(type: Type, taxiDocument: TaxiDocument): MarkupContent {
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

${ontologyDocs(type, taxiDocument)}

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
