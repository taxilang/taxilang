package lang.taxi.generators.rdf

import lang.taxi.types.Annotation

/**
 * The annotations the RDF importer writes on the declarations it generates.
 *
 * [taxi] holds their declarations.  Include it alongside the generated schema, so the
 * annotations resolve to these types.
 */
object RdfAnnotations {
   const val NAMESPACE = "lang.taxi.formats.rdf"

   /**
    * The version of the package that holds these declarations.  Change it whenever [taxi] changes.
    */
   const val VERSION = "2.0.0"
   const val IRI = "$NAMESPACE.Iri"
   const val OWL_STATEMENT = "$NAMESPACE.OwlStatement"
   const val DEPRECATED = "$NAMESPACE.Deprecated"

   /**
    * The source name [taxi] has when it's loaded with a project's RDF files (see [RdfTranspiler]).
    *
    * Each project with RDF files is loaded with its own copy. One load of a project and its dependencies keeps one.
    * A tool that loads several projects separately and compiles them together must keep only one too: it can find
    * each project's copy by this name.
    */
   const val SOURCE_NAME = "$NAMESPACE.taxi"

   val taxi = """
      namespace $NAMESPACE {
         [[
         The full IRI of the ontology term this declaration was imported from.
         The Taxi name is only a local alias: the IRI is the term's identity.
         ]]
         annotation Iri {
            value : String
         }

         [[
         Something the original ontology says here that Taxi doesn't enforce.

         Taxi keeps it for reference only: the compiler doesn't check it, and queries don't rely on it.
         It's written in OWL (Manchester syntax), with every term as its full IRI, so it can be read
         without the rest of the schema.  A declaration can have several.

         On a concept, or a line in a concept's body, it's a statement about every instance of the concept.
         For example, `<https://example.com/isPlayedBy> some <https://example.com/Person>` says each one has
         at least one player that is a Person.  On a relationship or semantic type, it's the property's
         domain or range, for example `Domain: <https://example.com/Bond> or <https://example.com/Loan>`.
         ]]
         annotation OwlStatement {
            value : String
         }

         [[
         Marks a declaration whose ontology term is deprecated (owl:deprecated true).
         replacedBy is the IRI of the term to use instead, when the ontology names one.
         ]]
         annotation Deprecated {
            replacedBy : String?
         }
      }
   """.trimIndent()

   fun iri(iri: String): Annotation = Annotation(IRI, mapOf("value" to iri))

   fun owlStatement(axiom: String): Annotation = Annotation(OWL_STATEMENT, mapOf("value" to axiom))

   fun deprecated(replacedBy: String? = null): Annotation {
      val parameters = if (replacedBy == null) emptyMap() else mapOf("replacedBy" to replacedBy)
      return Annotation(DEPRECATED, parameters)
   }
}
