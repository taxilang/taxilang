package lang.taxi.generators.rdf

import lang.taxi.types.Annotation

/**
 * The annotations the RDF importer writes on the declarations it generates.
 *
 * They're declared in the [PACKAGE] package, which is compiled alongside the generated schema.
 */
object RdfAnnotations {
   const val NAMESPACE = "lang.taxi.formats.rdf"
   const val IRI = "$NAMESPACE.Iri"
   const val OWL_STATEMENT = "$NAMESPACE.OwlStatement"
   const val DEPRECATED = "$NAMESPACE.Deprecated"

   /**
    * The Taxi package that declares these annotations. A project with RDF files depends on it.
    * Its source is in `taxi-packages/rdf` in the Taxi repository.
    */
   const val PACKAGE = "taxi/rdf"

   /** The latest version of the [PACKAGE] package, given in the line to add to taxi.conf. Any version works */
   const val PACKAGE_VERSION = "0.1.0"

   fun iri(iri: String): Annotation = Annotation(IRI, mapOf("value" to iri))

   fun owlStatement(axiom: String): Annotation = Annotation(OWL_STATEMENT, mapOf("value" to axiom))

   fun deprecated(replacedBy: String? = null): Annotation {
      val parameters = if (replacedBy == null) emptyMap() else mapOf("replacedBy" to replacedBy)
      return Annotation(DEPRECATED, parameters)
   }
}
