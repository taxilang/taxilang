package lang.taxi.lsp.completion.engine.providers

import lang.taxi.TaxiDocument
import lang.taxi.TaxiParser
import lang.taxi.compiler.SymbolKind
import lang.taxi.findNamespace
import lang.taxi.lsp.completion.TypeCompletionBuilder
import lang.taxi.lsp.completion.engine.CompletionContext
import lang.taxi.lsp.completion.engine.CompletionRuleProvider
import lang.taxi.ontology.Cardinality
import lang.taxi.ontology.EffectiveMember
import lang.taxi.ontology.Relationship
import lang.taxi.types.AnnotationType
import lang.taxi.types.Arrays
import lang.taxi.types.Concept
import lang.taxi.types.ObjectType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type
import lang.taxi.types.TypeKind
import org.antlr.v4.runtime.ParserRuleContext
import org.eclipse.lsp4j.CompletionItem

/**
 * Completions inside concept and relationship declarations, and after `::` where the left-hand side is
 * a concept or a relationship:
 *
 *  - `concept Person { <caret> }`              -> types that can be members (not models), and relationships.
 *                                                 A concept can take part in any relationship, so all of them are
 *                                                 offered, with the ones it already takes part in first.
 *  - `concept Bond { has<caret> -> BondIssuer }` -> only relationships, ranked the same way.
 *  - `concept Bond { hasIssuer -> <caret> }`   -> concepts.
 *  - `relationship worksFor: <caret> -> <caret>` -> concepts.
 *  - `field: T satisfies Person::<caret>`      -> the members of Person, including the ones it inherits.
 *  - `field: T = worksFor::<caret>`            -> the members of the concept that the relationship leads to.
 *                                                 When it has no target, semantic types (the query names the type
 *                                                 it wants), and the relationships that can be followed next.
 *  - `field: T = <caret>` in a projection      -> the relationships that can be followed from what's being projected.
 *
 * The generic type/function provider stands down in the first five of these (see [isOntologySlot]).
 * In the last one, the generic provider offers nothing (it's an expression), so these are offered alongside.
 */
class OntologyCompletionProvider(
   private val typeCompletionBuilder: TypeCompletionBuilder
) : CompletionRuleProvider {
   override val attachmentPoints: List<Class<out ParserRuleContext>> = listOf(
      TaxiParser.ConceptBodyContext::class.java,
      TaxiParser.ConceptMemberContext::class.java,
      TaxiParser.RelationshipDeclarationContext::class.java,
      TaxiParser.MemberReferenceContext::class.java,
      TaxiParser.ScalarAccessorExpressionContext::class.java,
   )

   override fun canProvideFor(context: CompletionContext, node: ParserRuleContext): Boolean =
      when (node) {
         is TaxiParser.ConceptBodyContext, is TaxiParser.ConceptMemberContext -> true
         is TaxiParser.RelationshipDeclarationContext -> context.relationshipEndSlot()
         is TaxiParser.MemberReferenceContext ->
            context.conceptForMemberBinding(node) != null || context.relationshipForTraversal(node) != null

         is TaxiParser.ScalarAccessorExpressionContext -> context.relationshipsInProjectionScope(node).isNotEmpty()
         else -> false
      }

   override fun provide(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> =
      when (node) {
         is TaxiParser.ConceptBodyContext, is TaxiParser.ConceptMemberContext -> conceptBodyItems(context, node)
         is TaxiParser.RelationshipDeclarationContext -> conceptItems(context)
         is TaxiParser.MemberReferenceContext -> {
            val concept = context.conceptForMemberBinding(node)
            if (concept != null) {
               // Binding a member that's gathered (`T[]`) is an error, so those aren't offered
               conceptMemberItems(context, concept) { it.cardinality != Cardinality.Many }
            } else {
               context.relationshipForTraversal(node)?.let { relationship -> traversalItems(context, relationship) } ?: emptyList()
            }
         }

         is TaxiParser.ScalarAccessorExpressionContext -> relationshipItems(context, context.relationshipsInProjectionScope(node))
         else -> emptyList()
      }

   private fun conceptBodyItems(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      return when {
         context.isNarrowingTargetSlot() -> conceptItems(context)
         context.isNarrowingNameSlot() -> conceptRelationshipItems(context, node)
         else -> memberTypeItems(context) + conceptRelationshipItems(context, node)
      }
   }

   /**
    * Every relationship, as a concept can take part in any of them.  The ones the concept already takes part in
    * (or a concept it inherits from does) are listed first.
    */
   private fun conceptRelationshipItems(context: CompletionContext, node: ParserRuleContext): List<CompletionItem> {
      val takingPart = context.relationshipsOfConcept(node).map { it.qualifiedName }.toSet()
      val relationships = context.ontologyDocuments().flatMap { it.relationships }.distinctBy { it.qualifiedName }
      return relationshipItems(context, relationships).zip(relationships).map { (item, relationship) ->
         val rank = if (relationship.qualifiedName in takingPart) "0" else "1"
         item.apply { sortText = "${rank}_${relationship.toQualifiedName().typeName}" }
      }
   }

   /** Scalar types and enums: what a traversal with no target can ask for. */
   private fun semanticTypeItems(context: CompletionContext): List<CompletionItem> =
      typeCompletionBuilder.getTypes(context.typeRepository, context.decorators) { _, type ->
         type !is AnnotationType && type !is Concept && !(type is ObjectType && (type.typeKind == TypeKind.Model || !type.isScalar))
      }

   /** Scalar types, enums and concepts.  Models (and annotations) can't be members of a concept. */
   private fun memberTypeItems(context: CompletionContext): List<CompletionItem> =
      typeCompletionBuilder.getTypes(context.typeRepository, context.decorators) { _, type ->
         type !is AnnotationType && !(type is ObjectType && type.typeKind == TypeKind.Model)
      }

   private fun conceptItems(context: CompletionContext): List<CompletionItem> =
      typeCompletionBuilder.getTypes(context.typeRepository, context.decorators) { _, type -> type is Concept }

   private fun conceptMemberItems(
      context: CompletionContext,
      concept: Concept,
      include: (EffectiveMember) -> Boolean = { true }
   ): List<CompletionItem> {
      val document = context.ontologyDocuments().firstOrNull() ?: return emptyList()
      return document.satisfaction.effectiveMembers(concept).members
         .filter(include)
         .map { member -> typeCompletionBuilder.buildCompletionItem(member.type, context.decorators) }
   }

   private fun traversalItems(context: CompletionContext, relationship: Relationship): List<CompletionItem> {
      val target = relationship.target?.let { Arrays.unwrapPossibleArrayType(it) } as? Concept
      if (target != null) {
         return conceptMemberItems(context, target)
      }
      // Nothing says what's at the other end, so the query names the semantic type it wants,
      // or follows another relationship
      val document = context.ontologyDocuments().firstOrNull()
      val nextRelationships = context.ontologyDocuments().flatMap { it.relationships }
         .distinctBy { it.qualifiedName }
         .filter { next -> document?.satisfaction?.participants(next)?.isNotEmpty() == true }
      return semanticTypeItems(context) + relationshipItems(context, nextRelationships)
   }

   private fun relationshipItems(context: CompletionContext, relationships: List<Relationship>): List<CompletionItem> =
      relationships.map { relationship ->
         typeCompletionBuilder.buildCompletionItem(relationship, relationship.toQualifiedName(), context.decorators)
      }
}

/**
 * True when the caret is somewhere that [OntologyCompletionProvider] answers, and the generic
 * type/function provider should stand down: inside a concept body or a relationship declaration,
 * or after `::` on a concept (in a field binding) or a relationship (when following it).
 */
internal fun CompletionContext.isOntologySlot(node: ParserRuleContext): Boolean {
   if (node.ancestor<TaxiParser.ConceptBodyContext>() != null) return true
   if (node.ancestor<TaxiParser.RelationshipDeclarationContext>() != null) return true
   val memberReference = node.ancestor<TaxiParser.MemberReferenceContext>() ?: return false
   return conceptForMemberBinding(memberReference) != null || relationshipForTraversal(memberReference) != null
}

/** The compiled documents to look up concepts and relationships in - the current one first, as it's the most up to date. */
internal fun CompletionContext.ontologyDocuments(): List<TaxiDocument> =
   listOfNotNull(document, lastSuccessfulCompilation?.document)

/** `relationship worksFor: <caret>` or `relationship worksFor: Person -> <caret>` */
private fun CompletionContext.relationshipEndSlot(): Boolean {
   val line = lineTextBeforeCaret ?: return false
   return RELATIONSHIP_SOURCE_BEFORE_CARET.containsMatchIn(line) || ARROW_TARGET_BEFORE_CARET.containsMatchIn(line)
}

private val RELATIONSHIP_SOURCE_BEFORE_CARET = Regex("""\brelationship\s+\w+\s*:\s*[\w.]*$""")

/** `->`, then the name being typed */
private val ARROW_TARGET_BEFORE_CARET = Regex("""->\s*[\w.]*$""")

/** `hasIssuer -> <caret>` in a concept body */
private fun CompletionContext.isNarrowingTargetSlot(): Boolean =
   lineTextBeforeCaret?.let { ARROW_TARGET_BEFORE_CARET.containsMatchIn(it) } == true

/** `has<caret> -> BondIssuer` in a concept body - the name in front of an arrow */
private fun CompletionContext.isNarrowingNameSlot(): Boolean {
   val before = lineTextBeforeCaret ?: return false
   val after = lineTextAfterCaret() ?: return false
   return NAME_ONLY_BEFORE_CARET.matches(before) && ARROW_AFTER_CARET.containsMatchIn(after)
}

/** Nothing on the line before the caret, other than the name being typed */
private val NAME_ONLY_BEFORE_CARET = Regex("""^\s*[\w.]*$""")

/** The rest of the name being typed, then `->` */
private val ARROW_AFTER_CARET = Regex("""^[\w.]*\s*->""")

private fun CompletionContext.lineTextAfterCaret(): String? {
   val line = sourceText?.split("\n")?.getOrNull(position.line) ?: return null
   return line.substring(minOf(position.character, line.length))
}

/**
 * The relationships the concept around [node] already takes part in: it, or a concept it inherits from, is their
 * source or lists them in its body.
 */
private fun CompletionContext.relationshipsOfConcept(node: ParserRuleContext): List<Relationship> {
   val declaration = node.ancestor<TaxiParser.ConceptDeclarationContext>() ?: return emptyList()
   val documents = ontologyDocuments()
   val conceptName = QualifiedName(declaration.findNamespace(), declaration.identifier().text).fullyQualifiedName
   // The concept itself may not compile while it's being edited, so its parents are also read from its `inherits` list
   val inheritedNames = declaration.listOfInheritedTypes()?.typeReference().orEmpty().mapNotNull { reference ->
      runCatching { compilationResult.compiler.lookupTypeByName(reference).fullyQualifiedName }.getOrNull()
   }
   val conceptNames = (listOf(conceptName) + inheritedNames).flatMap { name ->
      val concept = documents.firstNotNullOfOrNull { document -> document.conceptOrNull(name) }
      listOf(name) + (concept?.allInheritedTypes?.map { it.qualifiedName } ?: emptyList())
   }.toSet()
   val listed = conceptNames.flatMap { name ->
      documents.firstNotNullOfOrNull { document -> document.conceptOrNull(name) }
         ?.let { concept -> concept.participations.map { it.relationship } + concept.restrictions.map { it.relationship } }
         .orEmpty()
   }
   val asSource = documents.flatMap { it.relationships }
      .filter { relationship -> relationship.source?.qualifiedName in conceptNames }
   return (asSource + listed).distinctBy { it.qualifiedName }
}

/**
 * The concept on the left of `::` in a field binding - eg: `Person` in `field: T satisfies Person::<caret>` -
 * or null if [memberReference] isn't in a field binding, or its left-hand side isn't a concept.
 */
internal fun CompletionContext.conceptForMemberBinding(memberReference: TaxiParser.MemberReferenceContext): Concept? {
   val reference = memberReference.parent as? TaxiParser.ServiceOrMemberReferenceContext ?: return null
   if (reference.ancestor<TaxiParser.MemberBindingContext>() == null) return null
   val typeReference = reference.typeReference() ?: return null
   val name = runCatching { compilationResult.compiler.lookupTypeByName(typeReference).fullyQualifiedName }.getOrNull()
      ?: return null
   return ontologyDocuments().firstNotNullOfOrNull { it.conceptOrNull(name) }
}

/**
 * The relationship being followed on the left of `::` - eg: `worksFor` in `field: T = worksFor::<caret>` -
 * or null if the left-hand side isn't a relationship.
 */
internal fun CompletionContext.relationshipForTraversal(memberReference: TaxiParser.MemberReferenceContext): Relationship? {
   val expression = memberReference.parent as? TaxiParser.ExpressionGroupContext ?: return null
   val lhs = expression.expressionGroup()?.firstOrNull() ?: return null
   val name = lhs.text.takeIf { it.isNotBlank() && it.all { char -> char.isLetterOrDigit() || char == '_' || char == '.' } }
      ?: return null
   val qualifiedName = compilationResult.compiler.lookupSymbolByName(name, lhs, SymbolKind.RELATIONSHIP).getOrNull()
      ?: return null
   return ontologyDocuments().firstOrNull { it.containsRelationship(qualifiedName) }?.relationship(qualifiedName)
}

/**
 * The relationships that can be followed from a field of a query's projection - those that the type being found
 * takes part in, if it's a concept, or that a concept the found model declares that it satisfies takes part in.
 * eg: `find { Employee } as { employer: LegalEntityName? = <caret> }`
 *
 * Only the top-level projection of a query is considered.  Nested projections change what's in scope,
 * and that can't be worked out reliably while the query is being typed.
 */
internal fun CompletionContext.relationshipsInProjectionScope(node: ParserRuleContext): List<Relationship> {
   val anonymousType = node.ancestor<TaxiParser.AnonymousTypeDefinitionContext>() ?: return emptyList()
   val projection = anonymousType.parent as? TaxiParser.TypeProjectionContext ?: return emptyList()
   // Between the projection and the query, there should only be the expression that holds the projection
   var current: ParserRuleContext? = projection.parent as? ParserRuleContext
   while (current is TaxiParser.ExpressionAtomContext || current is TaxiParser.ExpressionGroupContext) {
      current = current.parent as? ParserRuleContext
   }
   val query = when (current) {
      is TaxiParser.QueryOrMutationContext -> current
      // While the field's value is empty (`field: T = <caret>`), the parser recovers by splitting the projection
      // away from its query, so it ends up straight after the query instead of inside it.
      is TaxiParser.ToplevelObjectContext -> current.previousSibling()
         ?.firstDescendant(TaxiParser.QueryOrMutationContext::class.java)
         ?.takeIf { it.expressionGroup() == null }

      else -> null
   } ?: return emptyList()
   val target = query.queryInputExpressionGroup()?.firstDescendant(TaxiParser.TypeReferenceContext::class.java) ?: return emptyList()
   val targetName = runCatching { compilationResult.compiler.lookupTypeByName(target).fullyQualifiedName }.getOrNull()
      ?: return emptyList()
   val documents = ontologyDocuments()
   val document = documents.firstOrNull { it.containsType(targetName) } ?: return emptyList()
   val sourceConcepts: List<Concept> = when (val targetType = document.type(targetName)) {
      is Concept -> listOf(targetType)
      is ObjectType -> document.satisfaction.declaredConcepts(targetType)
      else -> emptyList()
   }
   return documents.flatMap { it.relationships }
      .distinctBy { it.qualifiedName }
      .filter { relationship -> sourceConcepts.any { concept -> document.satisfaction.takesPart(concept, relationship) } }
}

/** True when [this] node is in the value of a field - eg: after the `=` in `field: T = <caret>` */
internal fun ParserRuleContext.isInsideFieldValue(): Boolean = ancestor<TaxiParser.AccessorContext>() != null

private fun TaxiDocument.conceptOrNull(qualifiedName: String): Concept? =
   if (containsType(qualifiedName)) type(qualifiedName) as? Concept else null

/** The nearest ancestor of type [T] (or this node itself), searching strictly upward. */
private inline fun <reified T : ParserRuleContext> ParserRuleContext.ancestor(): T? =
   generateSequence(this) { it.parent as? ParserRuleContext }.filterIsInstance<T>().firstOrNull()

private fun ParserRuleContext.previousSibling(): ParserRuleContext? {
   val siblings = (parent as? ParserRuleContext)?.children?.filterIsInstance<ParserRuleContext>() ?: return null
   val index = siblings.indexOfFirst { it === this }
   return if (index > 0) siblings[index - 1] else null
}

/** The first node of type [type] under this one (or this node itself), depth first. */
private fun <T : ParserRuleContext> ParserRuleContext.firstDescendant(type: Class<T>): T? {
   if (type.isInstance(this)) return type.cast(this)
   return children.orEmpty().filterIsInstance<ParserRuleContext>().firstNotNullOfOrNull { it.firstDescendant(type) }
}
