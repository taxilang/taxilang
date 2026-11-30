package lang.taxi.generators.rdf

import org.eclipse.rdf4j.model.IRI
import org.eclipse.rdf4j.model.Literal
import org.eclipse.rdf4j.model.Resource
import org.eclipse.rdf4j.model.Value
import org.eclipse.rdf4j.model.vocabulary.OWL
import org.eclipse.rdf4j.model.vocabulary.XSD

/**
 * Writes OWL class expressions in OWL Manchester syntax, with every IRI in full, in angle brackets,
 * so the text stands on its own.  eg: `<https://…/isPlayedBy> some <https://…/Person>`.
 *
 * Used for the axioms the importer keeps as `@OwlStatement` annotations.
 */
internal class ManchesterSyntax(private val graph: OntologyGraph) {
   companion object {
      /**
       * True when the text can be written as a Taxi string exactly.  Taxi strings are read as written, without
       * unescaping, so one can't hold a double quote or a backslash.  Manchester syntax quotes literal values,
       * so an axiom that names a literal value (eg: `<p> value "true"^^<…#boolean>`) can't be kept.
       */
      fun fitsInAnnotation(text: String): Boolean = text.none { it == '"' || it == '\\' }

      private val FACETS = mapOf(
         "minInclusive" to ">=",
         "minExclusive" to ">",
         "maxInclusive" to "<=",
         "maxExclusive" to "<",
         "length" to "length",
         "minLength" to "minLength",
         "maxLength" to "maxLength",
         "pattern" to "pattern",
         "langRange" to "langRange"
      )
   }

   /**
    * A class expression: a named class, or an anonymous one (a restriction, union, intersection, complement or
    * list of individuals).  Null when the expression uses something this can't write, such as a malformed list.
    */
   fun classExpression(value: Value): String? = expression(value, nested = false, visited = emptySet())

   /**
    * A restriction, eg: `<p> some <D>` or `<p> exactly 1 <D>`.  Null when it can't be written.
    */
   fun restriction(node: Resource): String? = restriction(node, emptySet())

   private fun expression(value: Value, nested: Boolean, visited: Set<Resource>): String? {
      return when (value) {
         is IRI -> iri(value)
         is Resource -> {
            if (value in visited) return null
            val seen = visited + value
            val text = when (val expression = graph.classExpression(value)) {
               is ClassExpression.Restriction -> restriction(value, seen)
               is ClassExpression.Union -> joined(expression.members, "or", seen)
               is ClassExpression.Intersection -> joined(expression.members, "and", seen)
               is ClassExpression.Complement ->
                  graph.objects(value, OWL.COMPLEMENTOF).singleOrNull()?.let { expression(it, nested = true, seen) }?.let { "not $it" }

               is ClassExpression.OneOf -> expression.members.map { literalOrIndividual(it) }
                  .takeIf { it.isNotEmpty() }
                  ?.joinToString(", ", prefix = "{", postfix = "}")

               is ClassExpression.Other -> datatypeExpression(value, seen)
            } ?: return null
            if (nested && needsBrackets(value)) "($text)" else text
         }

         else -> null
      }
   }

   private fun needsBrackets(node: Resource): Boolean = when (graph.classExpression(node)) {
      is ClassExpression.OneOf -> false
      else -> true
   }

   private fun joined(members: List<Value>, keyword: String, visited: Set<Resource>): String? {
      if (members.isEmpty()) return null
      val parts = members.map { expression(it, nested = true, visited) ?: return null }
      return parts.joinToString(" $keyword ")
   }

   private fun restriction(node: Resource, visited: Set<Resource>): String? {
      val property = graph.objects(node, OWL.ONPROPERTY).singleOrNull()?.let { property(it) } ?: return null
      fun filler(predicate: IRI): String? = graph.objects(node, predicate).singleOrNull()?.let { expression(it, nested = true, visited) }
      fun qualifier(): String? {
         val qualifiers = graph.objects(node, OWL.ONCLASS) + graph.objects(node, OWL.ONDATARANGE)
         return qualifiers.singleOrNull()?.let { expression(it, nested = true, visited) }
      }

      fun counted(keyword: String, predicate: IRI, qualified: Boolean): String? {
         val count = graph.integer(node, predicate) ?: return null
         if (!qualified) return "$property $keyword $count"
         val qualifier = qualifier() ?: return null
         return "$property $keyword $count $qualifier"
      }

      return when {
         graph.objects(node, OWL.SOMEVALUESFROM).isNotEmpty() -> filler(OWL.SOMEVALUESFROM)?.let { "$property some $it" }
         graph.objects(node, OWL.ALLVALUESFROM).isNotEmpty() -> filler(OWL.ALLVALUESFROM)?.let { "$property only $it" }
         graph.objects(node, OWL.HASVALUE).isNotEmpty() ->
            graph.objects(node, OWL.HASVALUE).singleOrNull()?.let { literalOrIndividual(it) }?.let { "$property value $it" }

         graph.objects(node, OWL.HASSELF).isNotEmpty() -> "$property Self"
         graph.objects(node, OWL.QUALIFIEDCARDINALITY).isNotEmpty() -> counted("exactly", OWL.QUALIFIEDCARDINALITY, qualified = true)
         graph.objects(node, OWL.MINQUALIFIEDCARDINALITY).isNotEmpty() -> counted("min", OWL.MINQUALIFIEDCARDINALITY, qualified = true)
         graph.objects(node, OWL.MAXQUALIFIEDCARDINALITY).isNotEmpty() -> counted("max", OWL.MAXQUALIFIEDCARDINALITY, qualified = true)
         graph.objects(node, OWL.CARDINALITY).isNotEmpty() -> counted("exactly", OWL.CARDINALITY, qualified = false)
         graph.objects(node, OWL.MINCARDINALITY).isNotEmpty() -> counted("min", OWL.MINCARDINALITY, qualified = false)
         graph.objects(node, OWL.MAXCARDINALITY).isNotEmpty() -> counted("max", OWL.MAXCARDINALITY, qualified = false)
         else -> null
      }
   }

   /**
    * A property, or the inverse of one: `inverse <p>`.
    */
   private fun property(value: Value): String? = when (value) {
      is IRI -> iri(value)
      is Resource -> graph.objects(value, OWL.INVERSEOF).singleOrNull()?.let { it as? IRI }?.let { "inverse ${iri(it)}" }
      else -> null
   }

   /**
    * A datatype restricted by facets, eg: `<xsd:integer>[>= 0]`.  Other anonymous classes can't be written.
    */
   private fun datatypeExpression(node: Resource, visited: Set<Resource>): String? {
      val datatype = graph.objects(node, OWL.ONDATATYPE).singleOrNull() as? IRI ?: return null
      val facets = graph.objects(node, OWL.WITHRESTRICTIONS).singleOrNull()?.let { graph.list(it) } ?: return null
      val written = facets.map { facetNode ->
         val facet = (facetNode as? Resource)?.let { graph.model.filter(it, null, null).firstOrNull() } ?: return null
         graph.markUsed(facet)
         val symbol = FACETS[facet.predicate.localName] ?: return null
         "$symbol ${literalOrIndividual(facet.`object`) ?: return null}"
      }
      return "${iri(datatype)}[${written.joinToString(", ")}]"
   }

   private fun literalOrIndividual(value: Value): String? = when (value) {
      is IRI -> iri(value)
      is Literal -> literal(value)
      else -> null
   }

   private fun literal(literal: Literal): String {
      val text = "\"" + literal.label.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
      val language = literal.language.orElse(null)
      return when {
         language != null -> "$text@$language"
         else -> "$text^^${iri(literal.datatype ?: XSD.STRING)}"
      }
   }

   private fun iri(iri: IRI): String = "<${iri.stringValue()}>"
}
