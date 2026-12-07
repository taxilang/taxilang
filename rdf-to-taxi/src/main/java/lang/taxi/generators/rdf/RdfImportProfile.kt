package lang.taxi.generators.rdf

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigIncludeContext
import com.typesafe.config.ConfigIncluder
import com.typesafe.config.ConfigIncluderClasspath
import com.typesafe.config.ConfigIncluderFile
import com.typesafe.config.ConfigIncluderURL
import com.typesafe.config.ConfigObject
import com.typesafe.config.ConfigParseOptions
import com.typesafe.config.ConfigResolveOptions
import java.io.File
import java.net.URL
import lang.taxi.generators.TypeFilters
import lang.taxi.ontology.Cardinality
import java.nio.file.Path

/**
 * Everything the importer can't work out from the ontology on its own.
 * The ontology and the profile together decide the output.
 *
 * Usually read from an `ontology-import.conf` HOCON file beside a project's RDF files (see [RdfProjectSettings]), eg:
 *
 * ```
 * source {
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
    * Empty means each term's base is the name of the ontology it belongs to (see [OntologyModules]).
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
    * The lock file that records the name given to every term, so later imports keep them.
    * Relative to [baseDirectory].
    */
   val lockFile: String = NameLock.DEFAULT_FILE_NAME,
   /**
    * When false (the default), `taxi build` fails when the RDF files would remove, rename or change the kind of
    * a declaration the lock file records.
    */
   val allowBreakingChanges: Boolean = false,
   /**
    * The class to use as a relationship's target when an object property has no usable range, or its range is a union.
    * Without it, such a property is written with no target, and a union range is kept as an `@OwlStatement`.
    */
   val missingRange: String? = null,
   /**
    * The directory a relative [lockFile] is resolved against.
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
            fromConfig(ConfigFactory.parseFile(path.toFile(), PROFILE_PARSE_OPTIONS).resolve(PROFILE_RESOLVE_OPTIONS), path.toAbsolutePath().parent)
         }
      }

      fun parse(hocon: String, baseDirectory: Path? = null): RdfImportProfile {
         return readingConfig("the import profile") {
            fromConfig(ConfigFactory.parseString(hocon, PROFILE_PARSE_OPTIONS).resolve(PROFILE_RESOLVE_OPTIONS), baseDirectory)
         }
      }

      /**
       * A profile comes with a package, so it may have been written by anyone. It's read on its own: `include` is
       * refused, so it can't read other files or URLs, and a `${...}` is only resolved against the profile itself,
       * never against environment variables or system properties, which could hold secrets.
       */
      private val PROFILE_PARSE_OPTIONS: ConfigParseOptions = ConfigParseOptions.defaults().setIncluder(NoIncludes)
      private val PROFILE_RESOLVE_OPTIONS: ConfigResolveOptions = ConfigResolveOptions.noSystem()

      /** Refuses every kind of `include` */
      private object NoIncludes : ConfigIncluder, ConfigIncluderFile, ConfigIncluderURL, ConfigIncluderClasspath {
         private fun refuse(what: String): Nothing =
            throw ConfigException.Generic("an import profile can't include other files or URLs (it includes $what)")

         override fun withFallback(fallback: ConfigIncluder): ConfigIncluder = this
         override fun include(context: ConfigIncludeContext, what: String): ConfigObject = refuse(what)
         override fun includeFile(context: ConfigIncludeContext, what: File): ConfigObject = refuse(what.toString())
         override fun includeURL(context: ConfigIncludeContext, what: URL): ConfigObject = refuse(what.toString())
         override fun includeResources(context: ConfigIncludeContext, what: String): ConfigObject = refuse(what)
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
            SourceSettings(language = sourceConfig.stringOrNull("language") ?: sourceDefaults.language)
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
            lockFile = config.stringOrNull("lockFile") ?: defaults.lockFile,
            allowBreakingChanges = if (config.hasPath("allowBreakingChanges")) config.getBoolean("allowBreakingChanges") else defaults.allowBreakingChanges,
            missingRange = config.stringOrNull("missingRange"),
            baseDirectory = baseDirectory
         )
      }

      private fun Config.stringOrNull(path: String): String? = if (hasPath(path)) getString(path) else null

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
 * The profile and the ontology don't agree, eg: the profile names a class the ontology doesn't contain.
 */
class RdfImportException(message: String) : RuntimeException(message)
