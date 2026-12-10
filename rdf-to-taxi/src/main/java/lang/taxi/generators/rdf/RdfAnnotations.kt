package lang.taxi.generators.rdf

import lang.taxi.types.Annotation

/**
 * The annotations the RDF importer writes on the declarations it generates.
 *
 * They're declared in the [PACKAGE] package. Like Avro's annotations, a project needn't depend on it: the compiler
 * accepts an annotation it has no declaration for. A host that compiles projects together (Orbital) can compile
 * [taxi] once alongside them, so the annotations resolve.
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

   /** The latest version of the [PACKAGE] package */
   const val PACKAGE_VERSION = "0.1.0"

   /** The declarations in the [PACKAGE] package (its `src/rdf.taxi`, shipped in this jar) */
   val taxi: String by lazy {
      RdfAnnotations::class.java.getResource("rdf.taxi")?.readText()
         ?: error("rdf.taxi is missing from the rdf-to-taxi jar")
   }

   fun iri(iri: String): Annotation = Annotation(IRI, mapOf("value" to iri))

   fun owlStatement(axiom: String): Annotation = Annotation(OWL_STATEMENT, mapOf("value" to axiom))

   fun deprecated(replacedBy: String? = null): Annotation {
      val parameters = if (replacedBy == null) emptyMap() else mapOf("replacedBy" to replacedBy)
      return Annotation(DEPRECATED, parameters)
   }
}
