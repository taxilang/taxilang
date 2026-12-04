package lang.taxi.generators.rdf

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigFactory
import lang.taxi.generators.TypeFilters
import lang.taxi.ontology.Cardinality
import lang.taxi.sources.SourceLocation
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
 * enums: ["https://ontology.acme.example/fi/Currency"]
 * collapse: ["https://ontology.acme.example/fi/Identifier"]
 * packages {
 *    "acme/ontology-fi": ["https://ontology.acme.example/fi/"]
 *    "acme/ontology-party": ["https://ontology.acme.example/party/"]
 * }
 * version: "1.0.0"
 * missingDomain: "https://ontology.acme.example/fi/Party"
 * missingRange: "https://ontology.acme.example/fi/Party"
 * ```
 *
 * An entry in [enums] or [collapse] that names an IRI the ontology doesn't mention is an error,
 * so entries that have gone stale are noticed.
 */
data class RdfImportProfile(
   val source: SourceSettings = SourceSettings(),
   /**
    * Maps an ontology's namespace IRI to the Taxi namespace its terms are written into.
    * When several entries match a term's IRI, the longest wins.
    */
   val namespaces: Map<String, String> = emptyMap(),
   /**
    * The namespace that terms whose IRI doesn't match any entry in [namespaces] are written under.
    * Each such ontology namespace gets its own namespace inside it, named after the prefix the source files declare
    * for it: with `fibo`, `dct:description` is written as `fibo.dct.Description`.
    * Empty means each term's base is the last part of the name of the package it's written into (eg: `qudt` for `taxonomies/qudt`).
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
    * Classes whose named individuals are a closed set, imported as enums.
    * Classes defined with `owl:oneOf` are imported as enums without being listed here.
    */
   val enums: List<String> = emptyList(),
   /**
    * Classes that only wrap a value (such as an identifier class holding the identifier's text).
    * Each, and every class that inherits from it, is imported as a semantic type rather than a concept.
    */
   val collapse: List<String> = emptyList(),
   /**
    * The class to use as a relationship's source when an object property has no usable domain.
    * Without it, such a property is written with no source, and the classes whose restrictions use it take part in it.
    */
   val missingDomain: String? = null,
   /**
    * Groups ontology modules into Taxi packages: each package name (`organisation/name`) maps to the IRIs of
    * the ontologies it holds.  An entry can also be a namespace IRI: a term goes in the package whose entry is the
    * longest prefix of its IRI.  When empty, there's one package per `owl:Ontology`.
    */
   val packages: Map<String, List<String>> = emptyMap(),
   /**
    * The organisation used to name packages when [packages] is empty.  eg: `imported/fi` for `https://ontology.acme.example/fi/`.
    */
   val packageOrganisation: String = "imported",
   /**
    * The package for terms that no ontology in the loaded files defines.  When not set, `<packageOrganisation>/shared` is used.
    */
   val defaultPackage: String? = null,
   /**
    * The version for packages whose ontologies don't give one in `owl:versionInfo`.
    */
   val version: String = "0.1.0",
   /**
    * The package holding the `lang.taxi.formats.rdf` annotations that every generated package uses.
    */
   val annotationsPackage: String = "taxi/rdf-annotations",
   /**
    * The lock file that records the name given to every term, so later imports keep them.
    * Relative to [baseDirectory].
    */
   val lockFile: String = NameLock.DEFAULT_FILE_NAME,
   /**
    * When false (the default), an import that would remove, rename or change the kind of a declaration
    * since the last import writes only its report.
    */
   val allowBreakingChanges: Boolean = false,
   /**
    * The class to use as a relationship's target when an object property has no usable range, or its range is a union.
    * Without it, such a property is written with no target, and a union range is kept as an `@OwlStatement`.
    */
   val missingRange: String? = null,
   /**
    * The directory that relative paths in [SourceSettings.files] are resolved against.
    * When loaded from a file, this is the file's directory.
    */
   val baseDirectory: Path? = null
) {
   init {
      // Checked here, as a namespace Taxi can't read would only show up when the generated Taxi fails to compile
      val unreadable = namespaces.filterValues { !TermNames.isReadableNamespace(it) }.map { (iri, namespace) -> "namespaces \"$iri\": \"$namespace\"" } +
         listOfNotNull("defaultNamespace: \"$defaultNamespace\"".takeIf { defaultNamespace.isNotEmpty() && !TermNames.isReadableNamespace(defaultNamespace) })
      if (unreadable.isNotEmpty()) {
         throw RdfImportException(
            "The import profile has namespaces Taxi can't read. Each part between the dots must start with a letter or _, " +
               "contain only letters, digits and _, and not be a Taxi keyword (eg: external):\n" +
               unreadable.joinToString("\n") { " - $it" }
         )
      }
      // Declarations in Taxi's own namespaces are left out when schemas are written, so they'd silently disappear
      val reserved = (namespaces.values + defaultNamespace).filter { TypeFilters.isStdLibNamespace(it) }.distinct().sorted()
      if (reserved.isNotEmpty()) {
         throw RdfImportException(
            "Can't import into ${reserved.joinToString(", ")}: namespaces starting with lang.taxi, taxi.stdlib or taxi.http " +
               "are reserved for Taxi's own declarations. Choose another namespace in the profile."
         )
      }
   }

   companion object {
      const val DEFAULT_OPAQUE_LOCAL_NAME = "^[A-Za-z]+_[0-9]+$"

      /**
       * Reads a profile file.  Throws [RdfImportException] when the file doesn't exist or can't be read,
       * rather than importing with an empty profile.
       */
      fun load(path: Path): RdfImportProfile {
         if (!path.toFile().isFile) {
            throw RdfImportException("The import profile $path doesn't exist")
         }
         return readingConfig("the import profile $path") {
            fromConfig(ConfigFactory.parseFile(path.toFile()).resolve(), path.toAbsolutePath().parent)
         }
      }

      fun parse(hocon: String, baseDirectory: Path? = null): RdfImportProfile {
         return readingConfig("the import profile") { fromConfig(ConfigFactory.parseString(hocon).resolve(), baseDirectory) }
      }

      /**
       * Turns HOCON syntax errors and settings of the wrong type into an [RdfImportException].
       */
      private fun <T> readingConfig(description: String, read: () -> T): T {
         return try {
            read()
         } catch (e: ConfigException) {
            throw RdfImportException("Can't read $description: ${e.message}")
         }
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
            enums = config.stringListOrEmpty("enums"),
            collapse = config.stringListOrEmpty("collapse"),
            missingDomain = config.stringOrNull("missingDomain"),
            packages = config.stringListMap("packages"),
            packageOrganisation = config.stringOrNull("packageOrganisation") ?: defaults.packageOrganisation,
            defaultPackage = config.stringOrNull("defaultPackage"),
            version = config.stringOrNull("version") ?: defaults.version,
            annotationsPackage = config.stringOrNull("annotationsPackage") ?: defaults.annotationsPackage,
            lockFile = config.stringOrNull("lockFile") ?: defaults.lockFile,
            allowBreakingChanges = if (config.hasPath("allowBreakingChanges")) config.getBoolean("allowBreakingChanges") else defaults.allowBreakingChanges,
            missingRange = config.stringOrNull("missingRange"),
            baseDirectory = baseDirectory
         )
      }

      private fun Config.stringOrNull(path: String): String? = if (hasPath(path)) getString(path) else null

      /**
       * Reads an object whose keys are package names and whose values are lists of IRIs.
       */
      private fun Config.stringListMap(path: String): Map<String, List<String>> {
         if (!hasPath(path)) {
            return emptyMap()
         }
         return getObject(path).unwrapped()
            .map { (key, value) -> key to (value as List<*>).map { it.toString() } }
            .toMap()
      }

      private fun Config.stringListOrEmpty(path: String): List<String> = if (hasPath(path)) getStringList(path) else emptyList()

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
    * The lock file, resolved against [baseDirectory].
    */
   val lockFilePath: Path
      get() = Path.of(lockFile).let { path -> if (path.isAbsolute || baseDirectory == null) path else baseDirectory.resolve(path) }

   /**
    * The source files, resolved against [baseDirectory].
    */
   val sourcePaths: List<Path>
      get() = source.files.map { file ->
         val path = Path.of(file)
         if (path.isAbsolute || baseDirectory == null) path else baseDirectory.resolve(path)
      }

   /**
    * The Taxi namespace for a term, from the longest entry in [namespaces] that its IRI starts with,
    * or null if none does.
    */
   fun namespaceFor(iri: String): String? = namespaceEntryFor(iri)?.value

   private fun namespaceEntryFor(iri: String): Map.Entry<String, String>? {
      return namespaces.entries
         .filter { (namespaceIri, _) -> iri.startsWith(namespaceIri) }
         .maxByOrNull { (namespaceIri, _) -> namespaceIri.length }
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
            ?: throw RdfImportException("unstatedCardinality must be one of ${entries.joinToString { it.name.lowercase() }}, but was \"$value\"")
      }
   }
}

/**
 * The profile and the ontology don't agree (eg: the profile names a class the ontology doesn't contain),
 * or a file can't be read.
 *
 * When the problem is in one file, [fileName] is its name, as given to the importer, and [location] is where in
 * the file it is (line 1, column 0 when that isn't known). Otherwise [fileName] is null.
 */
class RdfImportException(
   message: String,
   val fileName: String? = null,
   val location: SourceLocation = SourceLocation(1, 0)
) : RuntimeException(message)
