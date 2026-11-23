package lang.taxi.generators.rdf

import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import lang.taxi.ontology.Cardinality
import java.nio.file.Path

/**
 * Everything the importer can't work out from the ontology on its own.
 * The ontology and the profile together decide the output.
 *
 * Usually read from a HOCON file that sits next to `taxi.conf` (see [RdfImportProfile.load]), eg:
 *
 * ```
 * source {
 *    files: ["ontologies/fi.ttl"]
 *    language: "en"
 * }
 * namespaces {
 *    "https://ontology.acme.example/fi/": "acme.fi"
 * }
 * names {
 *    "https://ontology.acme.example/fi/FI_0000417": "CouponRate"
 * }
 * opaqueLocalName: "^[A-Za-z]+_[0-9]+$"
 * unstatedCardinality: "many"
 * ```
 */
data class RdfImportProfile(
   val source: SourceSettings = SourceSettings(),
   /**
    * Maps an ontology's namespace IRI to the Taxi namespace its terms are written into.
    * When several entries match a term's IRI, the longest wins.
    */
   val namespaces: Map<String, String> = emptyMap(),
   /**
    * The Taxi namespace for terms whose IRI doesn't match any entry in [namespaces].
    * Empty means no namespace.
    */
   val defaultNamespace: String = "",
   /**
    * Explicit Taxi names for specific terms, keyed by the term's full IRI.
    * These always win over the names the importer derives.
    */
   val names: Map<String, String> = emptyMap(),
   /**
    * A local name that matches this pattern carries no meaning (eg: `FI_0000417`),
    * so the name is built from the term's label instead.
    */
   val opaqueLocalName: String = DEFAULT_OPAQUE_LOCAL_NAME,
   /**
    * The cardinality to use when the ontology says a property applies to a class
    * (eg: through `rdfs:domain`), but says nothing about how many values it has.
    */
   val unstatedCardinality: UnstatedCardinality = UnstatedCardinality.MANY,
   /**
    * The directory that relative paths in [SourceSettings.files] are resolved against.
    * When loaded from a file, this is the file's directory.
    */
   val baseDirectory: Path? = null
) {
   companion object {
      const val DEFAULT_OPAQUE_LOCAL_NAME = "^[A-Za-z]+_[0-9]+$"

      fun load(path: Path): RdfImportProfile {
         val config = ConfigFactory.parseFile(path.toFile()).resolve()
         return fromConfig(config, path.toAbsolutePath().parent)
      }

      fun parse(hocon: String, baseDirectory: Path? = null): RdfImportProfile {
         return fromConfig(ConfigFactory.parseString(hocon).resolve(), baseDirectory)
      }

      private fun fromConfig(config: Config, baseDirectory: Path?): RdfImportProfile {
         val defaults = RdfImportProfile()
         val sourceDefaults = SourceSettings()
         val source = if (config.hasPath("source")) {
            val sourceConfig = config.getConfig("source")
            SourceSettings(
               entry = sourceConfig.stringOrNull("entry"),
               files = if (sourceConfig.hasPath("files")) sourceConfig.getStringList("files") else sourceDefaults.files,
               language = sourceConfig.stringOrNull("language") ?: sourceDefaults.language
            )
         } else {
            sourceDefaults
         }
         return RdfImportProfile(
            source = source,
            namespaces = config.stringMap("namespaces"),
            defaultNamespace = config.stringOrNull("defaultNamespace") ?: defaults.defaultNamespace,
            names = config.stringMap("names"),
            opaqueLocalName = config.stringOrNull("opaqueLocalName") ?: defaults.opaqueLocalName,
            unstatedCardinality = config.stringOrNull("unstatedCardinality")
               ?.let { UnstatedCardinality.parse(it) }
               ?: defaults.unstatedCardinality,
            baseDirectory = baseDirectory
         )
      }

      private fun Config.stringOrNull(path: String): String? = if (hasPath(path)) getString(path) else null

      /**
       * Reads an object whose keys are IRIs.  IRIs contain dots and colons, so they're read as
       * whole keys of the object, rather than as paths.
       */
      private fun Config.stringMap(path: String): Map<String, String> {
         if (!hasPath(path)) {
            return emptyMap()
         }
         return getObject(path).unwrapped()
            .map { (key, value) -> key to value.toString() }
            .toMap()
      }
   }

   /**
    * [opaqueLocalName], compiled.
    */
   val opaqueLocalNamePattern: Regex = Regex(opaqueLocalName)

   /**
    * The source files, resolved against [baseDirectory].
    */
   val sourcePaths: List<Path>
      get() = source.files.map { file ->
         val path = Path.of(file)
         if (path.isAbsolute || baseDirectory == null) path else baseDirectory.resolve(path)
      }

   /**
    * The Taxi namespace for a term, from the longest entry in [namespaces] that its IRI starts with.
    */
   fun namespaceFor(iri: String): String {
      return namespaces.entries
         .filter { (namespaceIri, _) -> iri.startsWith(namespaceIri) }
         .maxByOrNull { (namespaceIri, _) -> namespaceIri.length }
         ?.value
         ?: defaultNamespace
   }
}

data class SourceSettings(
   /**
    * The IRI of the ontology being imported.  Not used yet, as each run imports everything in [files].
    */
   val entry: String? = null,
   val files: List<String> = emptyList(),
   /**
    * Labels, definitions and other text in this language are written into docs.  Text in other languages is left out.
    * Text with no language counts as this language.
    */
   val language: String = "en"
)

enum class UnstatedCardinality(val cardinality: Cardinality) {
   /**
    * `T[]`: the ontology doesn't limit the number of values.
    */
   MANY(Cardinality.Many),

   /**
    * `T?`: treat the property as single-valued unless the ontology says otherwise.
    */
   OPTIONAL(Cardinality.ZeroOrOne);

   companion object {
      fun parse(value: String): UnstatedCardinality {
         return entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
            ?: error("unstatedCardinality must be one of ${entries.joinToString { it.name.lowercase() }}, but was \"$value\"")
      }
   }
}
