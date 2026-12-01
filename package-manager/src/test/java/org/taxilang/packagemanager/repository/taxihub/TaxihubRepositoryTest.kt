package org.taxilang.packagemanager.repository.taxihub

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.string.shouldContain
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import lang.taxi.packages.Repository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.TaxiDependencyResolutionException
import org.taxilang.packagemanager.transports.TaxiFileSystemUtils
import org.taxilang.packagemanger.PackageManagerTest
import org.taxilang.packagemanger.loadProject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class TaxihubRepositoryTest {
   @field:TempDir
   lateinit var projectFolder: File

   @field:TempDir
   lateinit var cacheDir: File

   @field:TempDir
   lateinit var hubDir: File

   private fun rootProject(repository: Repository): Path {
      val (_, taxiConf) = PackageManagerTest.createTaxiProject(
         projectFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/0.1.0"),
         repositories = listOf(repository)
      )
      return taxiConf
   }

   @Test
   fun `resolves dependencies from a taxihub, which can be under a path`() {
      // The packages the hub has
      PackageManagerTest.createTaxiProject(
         hubDir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         dependencies = listOf("org.test/dependencyB/0.1.0"),
         typeNames = listOf("Person")
      )
      PackageManagerTest.createTaxiProject(hubDir.toPath(), identifier = "org.test/dependencyB/0.1.0", typeNames = listOf("Vehicle"))
      HubServer(hubDir.toPath()).use { hub ->
         val taxiConf = rootProject(Repository(url = hub.url + "/", name = "my-hub"))
         val packageManager = PackageManager.withDefaultRepositorySystem(ImporterConfig(cacheDir.toPath()))
         val loaded = packageManager.fetchDependencies(loadProject(taxiConf))

         loaded.map { it.identifier.id }.shouldContainExactlyInAnyOrder("org.test/dependencyA/0.1.0", "org.test/dependencyB/0.1.0")
         hub.requests.shouldContainExactlyInAnyOrder(
            "/hub/repository/taxi/org.test/dependencyA/0.1.0/taxi.conf",
            "/hub/repository/taxi/org.test/dependencyB/0.1.0/taxi.conf",
            "/hub/repository/taxi/org.test/dependencyA/0.1.0/dependencyA-0.1.0.zip",
            "/hub/repository/taxi/org.test/dependencyB/0.1.0/dependencyB-0.1.0.zip",
         )
      }
   }

   @Test
   fun `a repository of a type other than taxihub is reported as a problem with the dependency`() {
      val taxiConf = rootProject(Repository(url = "https://nexus.example.com", name = "nexus", type = "nexus"))
      val packageManager = PackageManager.withDefaultRepositorySystem(ImporterConfig(cacheDir.toPath()))
      val error = shouldThrow<TaxiDependencyResolutionException> { packageManager.fetchDependencies(loadProject(taxiConf)) }
      error.problems.single().message.shouldContain("nexus")
   }

   /**
    * Serves the projects that [PackageManagerTest.createTaxiProject] wrote under [root] at the paths a
    * taxihub uses, under `/hub`.
    */
   private class HubServer(private val root: Path) : AutoCloseable {
      private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
      val requests = CopyOnWriteArrayList<String>()
      val url: String get() = "http://127.0.0.1:${server.address.port}/hub"

      init {
         server.createContext("/") { exchange ->
            exchange.use {
               val path = exchange.requestURI.path
               requests.add(path)
               // /hub/repository/taxi/{org}/{name}/{version}/{file}
               val parts = path.removePrefix("/hub/repository/taxi/").split("/")
               val file = if (path.startsWith("/hub/repository/taxi/") && parts.size == 4) {
                  val (organisation, name, version, fileName) = parts
                  val projectDir = TaxiFileSystemUtils.projectPath(root, PackageIdentifier(ProjectName(organisation, name), version))
                  if (fileName == "taxi.conf") projectDir.resolve("taxi.conf") else projectDir.resolve("$name-$version.taxi.zip")
               } else null
               if (file != null && Files.isRegularFile(file)) {
                  val bytes = Files.readAllBytes(file)
                  exchange.sendResponseHeaders(200, bytes.size.toLong())
                  exchange.responseBody.write(bytes)
               } else {
                  exchange.sendResponseHeaders(404, -1)
               }
            }
         }
         server.start()
      }

      override fun close() = server.stop(0)
   }
}
