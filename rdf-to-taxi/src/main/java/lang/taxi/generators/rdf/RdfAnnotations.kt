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
   const val AXIOM = "$NAMESPACE.Axiom"
   const val DEPRECATED = "$NAMESPACE.Deprecated"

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
         An axiom from the ontology that Taxi keeps, but doesn't act on, written in OWL Manchester syntax
         with every IRI in full.  A declaration can have several.

         On a concept, or a line in a concept's body, it's a class the concept is a sub-class of,
         eg: `<https://example.com/isPlayedBy> some <https://example.com/Person>` says every instance
         has at least one player that is a Person.  On a relationship or semantic type, it's the
         property's domain or range, eg: `Domain: <https://example.com/Bond> or <https://example.com/Loan>`.
         ]]
         annotation Axiom {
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

   fun axiom(axiom: String): Annotation = Annotation(AXIOM, mapOf("value" to axiom))

   fun deprecated(replacedBy: String? = null): Annotation {
      val parameters = if (replacedBy == null) emptyMap() else mapOf("replacedBy" to replacedBy)
      return Annotation(DEPRECATED, parameters)
   }
}
