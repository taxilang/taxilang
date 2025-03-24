package lang.taxi.codegen

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.errors
import lang.taxi.packages.TaxiPackageSummary
import lang.taxi.packages.TaxiPackageSummaryWithSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.sources.SourceCode
import lang.taxi.utils.log
import lang.taxi.warnings
import mu.KotlinLogging
import org.apache.commons.io.FileUtils
import org.http4k.client.ApacheClient
import org.http4k.core.Method
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

class RemoteProjectLoader(
) {
   companion object {
      const val DEFAULT_API_PATH = "/api/schemas/packages"
      internal fun buildDownloadUrl(configLocation: String): URI = buildDownloadUrl(URI.create(configLocation))
      internal fun buildDownloadUrl(configLocation: URI): URI {
         return when {
            configLocation.path == "/" || configLocation.path == "" -> configLocation.resolve(DEFAULT_API_PATH)
            else -> configLocation
         }
      }
   }

   private val objectMapper = jacksonObjectMapper()
   private val httpClient = ApacheClient()

   /**
    * If the config location has no path, then the DEFAULT_PATH is appended (eg., passing https://orbitalhq.app will append the default path.
    * Otherwise, the configLocation is used.
    */
   fun loadRemoteTaxi(
      configLocation: URI,
      baseSaveLocation: String = "~/.taxi/codegen/remote-cache"
   ): Pair<List<CompilationError>, TaxiDocument> {
      val downloadUrl = buildDownloadUrl(configLocation).toASCIIString()
      val expandedBasePath = expandTildePath(baseSaveLocation)

      val latestEtag = getLatestEtag(expandedBasePath)

      // 2. Fetch the data from the URL
      log().info("Loading taxi project(s) from ${configLocation.toASCIIString()}")
      val response = httpClient(org.http4k.core.Request(Method.GET, downloadUrl).header("If-None-Match", latestEtag))
      val projectSources = when (response.status.code) {
         200 -> {
            val taxiPackages: List<TaxiPackageSummaryWithSources> = objectMapper.readValue(response.bodyString())
            saveTaxiPackages(taxiPackages, expandedBasePath)
            saveEtag(response.header("ETag"), expandedBasePath)

            readFromLocalCache(expandedBasePath)
         }

         304 -> {
            log().info("Server returned Not Modified - reusing saved Taxi projects at $expandedBasePath")
            readFromLocalCache(expandedBasePath)
         }
         else -> throw IllegalStateException("Failed to fetch from $downloadUrl: ${response.status}")
      }


      // 4. This is a placeholder for compiling the taxi document
      // Actual implementation would need to process the downloaded files
      val (messages, compiled) =  Compiler(sources = projectSources).compileWithMessages()
      log().info("Taxi compilation completed with ${messages.errors().size} errors and ${messages.warnings().size} warnings")
      return messages to compiled
   }

   private fun readFromLocalCache(expandedBasePath: Path): List<SourceCode> {
      val paths = findAllTaxiConfsBeneath(expandedBasePath)
      val projects = paths.map {
         TaxiSourcesLoader.loadPackage(it)
      }
      val allSources = projects.flatMap { it.sources }
      return allSources
   }

   private fun findAllTaxiConfsBeneath(path: Path): List<Path> {
      val taxiPaths = mutableListOf<Path>()
      fun searchDirectory(directory: Path) {
         try {
            Files.list(directory).use { paths ->
               paths.forEach { path ->
                  if (Files.isDirectory(path)) {
                     // Check if the directory contains a taxi.conf file
                     val taxiConfPath = path.resolve("taxi.conf")
                     if (Files.exists(taxiConfPath)) {
                        // Found a taxi.conf file, add the path to the result
                        taxiPaths.add(path.toAbsolutePath())
                     } else {
                        // No taxi.conf file found, continue recursion
                        searchDirectory(path)
                     }
                  }
               }
            }
         } catch (e: IOException) {
            // Handle potential IO exceptions during directory traversal
            println("Error searching directory $directory: ${e.message}")
         }
      }
      searchDirectory(path)
      return taxiPaths
   }

   private fun saveEtag(header: String?, expandedBasePath: Path) {
      val path = expandedBasePath.resolve(".cache")
      if (header != null) {
         path.writeText(header)
      } else {
         if (path.exists()) {
            path.toFile().delete()
         }
      }
   }

   private fun getLatestEtag(expandedBasePath: Path): String? {
      val path = expandedBasePath.resolve(".cache")
      return if (Files.exists(path)) {
         path.readText()
      } else null
   }

   @OptIn(ExperimentalPathApi::class)
   private fun saveTaxiPackages(taxiPackages: List<TaxiPackageSummaryWithSources>, basePath: Path) {
      if (basePath.isDirectory() && basePath.listDirectoryEntries().isNotEmpty()) {
         log().info("Deleting non-empty cache at ${basePath.toAbsolutePath()}")
         basePath.deleteRecursively()
      }

      taxiPackages.map { packageSources ->
         val projectDir = createProjectDirectory(basePath, packageSources.project)

         // Save the config file
         val configFile = File(projectDir, "taxi.conf")
         objectMapper.writeValue(configFile, packageSources.project)

         // Save the source files
         val srcDir = File(projectDir, "src")
         srcDir.mkdirs()

         packageSources.sources.forEach { sourceCode ->
            val sourceFile = srcDir.resolve(sourceCode.sourceName)
            sourceFile.parentFile.mkdirs()
            sourceFile.writeText(sourceCode.content)
         }

         // Save the readme if it exists
         packageSources.readme?.let { readme ->
            val readmeFile = File(projectDir, "README.md")
            readmeFile.writeText(readme.content)
         }

         projectDir
      }
      log().info("Saved taxi projects to $basePath")
   }

   private fun createProjectDirectory(basePath: Path, project: TaxiPackageSummary): File {
      val sanitizedName = project.name.replace('/', '-')
      val dirName = "$sanitizedName-${project.version}"
      val projectDir = basePath.resolve(dirName).toFile()
      projectDir.mkdirs()
      return projectDir
   }


   private fun expandTildePath(path: String): Path {
      return if (path.startsWith("~")) {
         Paths.get(System.getProperty("user.home"), path.substring(1)).toAbsolutePath()
      } else {
         Paths.get(path).toAbsolutePath()
      }
   }

}


///**
// * Intended for serving over rest endpoints, without being noisy,
// * or leaking sensitive details (like file system paths, etc)
// */
//data class LightTaxiPackageProject(
//   override val name: String,
//   override val version: String,
//   override val dependencies: Map<String, String>
//) : TaxiPackageSummary
//
//data class LightTaxiPackageSources(
//   val project: TaxiPackageSummary,
//   val sources: List<SourceCode>,
//   val readme: SourceCode?
//)
//
// data class SourceCode(
//   val sourceName: String,
//   val content: String,
//   var path: Path? = null,
//   val language: SourceCodeLanguage = SourceCodeLanguages.TAXI
//)
