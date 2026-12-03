package lang.taxi.packages

import com.typesafe.config.Config
import lang.taxi.linter.TaxiConfLinterRuleConfig
import lang.taxi.sources.SourceCode
import org.apache.commons.lang3.SystemUtils
import java.nio.file.Path
import kotlin.math.log

typealias GlobPattern = String
/**
 * The type of sources found under a specific path. (eg. pipelines, extensions, etc)
 */
typealias SourcesType = String

object SourcesTypes {
   val ORIGINAL_SOURCE: SourcesType = "@taxi/originalSources"
   val ORBITAL_CONFIG = "@orbital/config"
   val SOURCE_MAP = "@taxi/sourcemaps"

   /**
    * RDF / OWL ontology files, converted to Taxi when the project loads.
    * An optional `ontology-import.conf` import profile sits beside them.
    */
   val RDF: SourcesType = "@taxi/rdf"
}

data class TaxiPackageProject(
   override val name: String,
   override val version: String,
   val sourceRoot: String = ".",
   val output: String = "dist/",
   override val dependencies: Map<String, String> = emptyMap(),
   val repositories: List<Repository> = emptyList(),
   val plugins: Map<String, Config> = emptyMap(),
   val pluginSettings: PluginSettings = PluginSettings(),
   val publishToRepository: Repository? = null,
   val credentials: List<Credentials> = emptyList(),
   val taxiHome: Path = SystemUtils.getUserHome().toPath().resolve(".taxi/"),
   val linter: Map<String, TaxiConfLinterRuleConfig> = emptyMap(),
   val additionalSources: Map<SourcesType, GlobPattern> = emptyMap(),
   val taxiConfFile: Path? = null,
   val compilerOptions: CompilerOptions = CompilerOptions.DEFAULT
) : TaxiPackageSummary {
   val identifier: PackageIdentifier = PackageIdentifier(ProjectName.fromId(name), version)
   val dependencyPackages: List<PackageIdentifier> = dependencies.map { (projectId, version) ->
      PackageIdentifier(ProjectName.fromId(projectId), version)
   }
   val packageRootPath:Path? = taxiConfFile?.parent

   val sourceRootPath = packageRootPath?.resolve(sourceRoot)
}

/**
 * Intended to provide minimal package details,
 * to allow sources to be sent over the wire,
 * but not neccessarily power all build tooling (eg., plugins, etc).
 *
 * Added because when we expose TaxiPackageProject over server
 * endpoints, sensitive details, such as paths, etc can be exposed
 * (plus it's also very noisy)
 */
interface TaxiPackageSummary {
   val name: String
   val version: String
   val dependencies: Map<String, String>
}

data class TaxiPackageSources(val project: TaxiPackageProject, val sources: List<SourceCode>, val readme: SourceCode?)
