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
   const val VERSION = "1.0.0"
   const val IRI = "$NAMESPACE.Iri"
   const val SYNTHESIZED = "$NAMESPACE.Synthesized"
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
         Marks a declaration the importer created because the ontology needs one in Taxi,
         though no term in the ontology corresponds to it.
         Data written back out as RDF uses the IRI of the nearest ancestor that has one.
         ]]
         annotation Synthesized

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

   fun synthesized(): Annotation = Annotation(SYNTHESIZED)

   fun deprecated(replacedBy: String? = null): Annotation {
      val parameters = if (replacedBy == null) emptyMap() else mapOf("replacedBy" to replacedBy)
      return Annotation(DEPRECATED, parameters)
   }
}
