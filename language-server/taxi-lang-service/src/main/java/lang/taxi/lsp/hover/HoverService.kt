package lang.taxi.lsp.hover

import lang.taxi.TaxiDocument
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.compiler.SymbolKind
import lang.taxi.findNamespace
import lang.taxi.lsp.CompilationResult
import lang.taxi.lsp.completion.engine.providers.memberSignature
import lang.taxi.lsp.completion.normalizedUriPath
import lang.taxi.searchUpForRule
import lang.taxi.services.Operation
import lang.taxi.services.OperationScope
import lang.taxi.services.QueryOperation
import lang.taxi.services.Service
import lang.taxi.services.ServiceMember
import lang.taxi.services.Stream
import lang.taxi.services.Table
import lang.taxi.types.*
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.RuleContext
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
      val qualifiedName = when (context) {
         is TaxiParser.TypeReferenceContext -> compilationResult.compiler.lookupTypeByName(context)
         is TaxiParser.ListOfInheritedTypesContext -> compilationResult.compiler.lookupTypeByName(
            context.typeReference(
               0
            )
         )

         is TaxiParser.IdentifierContext -> {
            // WE could be a field in a model
            context.searchUpForRule<TypeReferenceContext>()
               ?.let { typeReference -> compilationResult.compiler.lookupTypeByName(typeReference) }
            // ... or we could be a model definition, in which case resolve the name from he identifier
               ?: context.let {
                  val namespace = context.findNamespace()
                  QualifiedName(namespace, context.text)
               }
         }

         else -> null
      }

      val documents = listOfNotNull(lastSuccessfulCompilationResult?.document, compilationResult.document)
      val content = getServiceMemberDoc(context, compilationResult, documents)
         ?: getTypeDoc(qualifiedName, lastSuccessfulCompilationResult, compilationResult)
         ?: getServiceDoc(context, compilationResult, documents)
      val hover = if (content != null) {
         Hover(content)
      } else {
         Hover(emptyList())
      }
      return CompletableFuture.completedFuture(hover)
   }

   private fun getTypeDoc(
      qualifiedName: QualifiedName?,
      lastSuccessfulCompilationResult: CompilationResult?,
      compilationResult: CompilationResult
   ): MarkupContent? {
      if (qualifiedName != null) {
         val taxiDocument = listOfNotNull(
            lastSuccessfulCompilationResult?.document,
            compilationResult.document
         ).firstOrNull()
         if (taxiDocument != null && taxiDocument.containsType(qualifiedName.fullyQualifiedName)) {
            val type = taxiDocument.type(qualifiedName)
            return generateDocumentation(type)
         }
      }
      return null
   }

   /**
    * Docs for the operation named in a `Service::operation` reference (eg., the `writeInvoiceReport`
    * in `call ParquetReportsBucket::writeInvoiceReport`), when the hover is over the operation name.
    */
   private fun getServiceMemberDoc(
      context: ParserRuleContext?,
      compilationResult: CompilationResult,
      documents: List<TaxiDocument>
   ): MarkupContent? {
      // Walk up through parents only: hovering the service name (a sibling of the member reference)
      // should not be treated as hovering the operation.
      val memberReference = generateSequence(context as RuleContext?) { it.parent }
         .filterIsInstance<TaxiParser.MemberReferenceContext>()
         .firstOrNull() ?: return null
      val serviceReference = when (val parent = memberReference.parent) {
         is TaxiParser.MutationContext -> parent.typeReference()
         is TaxiParser.OperationInvocationContext -> parent.typeReference()
         is TaxiParser.ServiceOrMemberReferenceContext -> parent.typeReference()
         else -> null
      } ?: return null
      val service = findService(serviceReference, compilationResult, documents) ?: return null
      val memberName = memberReference.typeReference()?.text ?: return null
      val member = service.members.firstOrNull { it.name == memberName } ?: return null
      return generateDocumentation(service, member)
   }

   /** Docs for a service, when the hover is over a service name (eg., `call ParquetReportsBucket::...`). */
   private fun getServiceDoc(
      context: ParserRuleContext?,
      compilationResult: CompilationResult,
      documents: List<TaxiDocument>
   ): MarkupContent? {
      val typeReference = when (context) {
         is TypeReferenceContext -> context
         is TaxiParser.IdentifierContext -> context.searchUpForRule<TypeReferenceContext>()
         else -> null
      } ?: return null
      val service = findService(typeReference, compilationResult, documents) ?: return null
      return generateDocumentation(service)
   }

   /** Resolves a (possibly unqualified or imported) service name to the compiled service. */
   private fun findService(
      serviceReference: TypeReferenceContext,
      compilationResult: CompilationResult,
      documents: List<TaxiDocument>
   ): Service? {
      val serviceName = compilationResult.compiler
         .lookupSymbolByName(serviceReference.text, serviceReference, SymbolKind.SERVICE)
         .getOrNull() ?: return null
      return documents.firstOrNull { it.containsService(serviceName) }?.service(serviceName)
   }

   private fun generateDocumentation(service: Service, member: ServiceMember): MarkupContent {
      val signature = when {
         member is Operation && member.scope == OperationScope.MUTATION -> "write operation "
         member is Operation -> "operation "
         member is QueryOperation -> "query "
         member is Stream -> "stream "
         member is Table -> "table "
         else -> ""
      } + memberSignature(member)
      val docs = """
## ${memberLabel(member)} ${member.name}

`${service.qualifiedName}::${member.name}`

```taxi
$signature
```
${typeDocSection(member.typeDoc)}

${getSource(member.compilationUnits)}
        """.trim()
      return MarkupContent("markdown", docs)
   }

   private fun memberLabel(member: ServiceMember): String = when (member) {
      is QueryOperation -> "query operation"
      is Stream -> "stream"
      is Table -> "table"
      else -> "operation"
   }

   private fun generateDocumentation(service: Service): MarkupContent {
      val docs = """
## service ${service.toQualifiedName().typeName}

`${service.qualifiedName}`

${typeDocSection(service.typeDoc)}

${getSource(service.compilationUnits)}
        """.trim()
      return MarkupContent("markdown", docs)
   }

   private fun typeDocSection(typeDoc: String?): String =
      if (!typeDoc.isNullOrBlank()) {
         "\n\n---\n\n" + typeDoc.trim() + "\n\n---\n\n"
      } else {
         ""
      }

   private fun generateDocumentation(type: Type): MarkupContent {
      val typeLabel = when (type) {
         is EnumType -> "enum"
         is ObjectType -> {
            if (type.fields.isNotEmpty()) {
               "model"
            } else {
               "type"
            }
         }

         else -> "type"
      }
      val typeDoc = typeDocSection(type.typeDoc)
      val docs = """
## $typeLabel ${type.toQualifiedName().typeName}

`${type.qualifiedName}`
${getInheritanceDocs(type)}

$typeDoc

${getSource(type.compilationUnits)}
        """.trim()
      return MarkupContent("markdown", docs)
   }

   private fun getSource(compilationUnits: List<CompilationUnit>): String {
      val src = compilationUnits.joinToString("\n---\n") {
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
