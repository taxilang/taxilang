package lang.taxi.codegen.cli

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import picocli.CommandLine
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.io.PrintWriter
import java.io.StringWriter

class CodegenCommandTest : DescribeSpec({

   fun filmsProject(): File {
      val dir = tempdir()
      dir.resolve("taxi.conf").writeText(
         """
         name: test/films
         version: 0.1.0
         sourceRoot: src/
         """.trimIndent()
      )
      dir.resolve("src").mkdirs()
      dir.resolve("src/films.taxi").writeText(
         """
         model Film {
            title : Title inherits String
         }
         """.trimIndent()
      )
      return dir
   }

   data class Result(val exitCode: Int, val out: String, val err: String)

   /** An HTTP server answering each path with a status and body, and 404 otherwise */
   fun fakeOrbital(vararg responses: Pair<String, Pair<Int, String>>): HttpServer {
      val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
      server.createContext("/") { exchange ->
         val (status, body) = responses.toMap()[exchange.requestURI.path] ?: (404 to """{"message":"Not found"}""")
         val bytes = body.toByteArray()
         exchange.sendResponseHeaders(status, bytes.size.toLong())
         exchange.responseBody.use { it.write(bytes) }
      }
      server.start()
      return server
   }

   fun run(vararg args: String): Result {
      val out = StringWriter()
      val err = StringWriter()
      val commandLine = CommandLine(CodegenCommand())
         .setOut(PrintWriter(out))
         .setErr(PrintWriter(err))
      val exitCode = commandLine.execute(*args)
      return Result(exitCode, out.toString(), err.toString())
   }

   describe("taxi-codegen") {
      it("writes the generated files for a query") {
         val project = filmsProject()
         val output = tempdir()
         val result = run(
            "--config", project.resolve("taxi.conf").path,
            "--output", output.path,
            "--source", "query FindFilms { find { Film[] } }",
            "--source-name", "src/App.tsx:3:20",
         )
         result.exitCode.shouldBe(0)
         output.resolve("queries.ts").readText().shouldContain("export const FindFilms")
      }

      it("reports a compilation error at its position in the source file, and fails") {
         val project = filmsProject()
         val result = run(
            "--config", project.resolve("taxi.conf").path,
            "--output", tempdir().path,
            "--source", "query FindFilms {\n   find { Flim[] }\n}",
            "--source-name", "src/App.tsx:3:20",
         )
         result.exitCode.shouldBe(2)
         // The second line of the query is line 4 of the file, and "Flim" is at column 11
         result.err.shouldContain("src/App.tsx:4:11 - Flim is not a defined type")
      }

      it("reports a missing taxi project without a stack trace") {
         val result = run("--config", "does/not/exist/taxi.conf", "--source", "find { Film }")
         result.exitCode.shouldBe(2)
         result.err.shouldContain("Taxi project not found at does/not/exist/taxi.conf")
      }

      it("reads queries from a sources file") {
         val project = filmsProject()
         val output = tempdir()
         val sourcesFile = tempdir().resolve("sources.json")
         sourcesFile.writeText("""[{"content": "query FindFilms {\n   find { Flim[] }\n}", "name": "src/App.tsx:3:20"}]""")
         val result = run(
            "--config", project.resolve("taxi.conf").path,
            "--output", output.path,
            "--sources-file", sourcesFile.path,
         )
         result.exitCode.shouldBe(2)
         result.err.shouldContain("src/App.tsx:4:11 - Flim is not a defined type")
      }

      it("compiles against the schema of an Orbital workspace") {
         val sources = """[
            {"name": "films.taxi", "language": "taxi", "packageQualifiedName": "[test/films/0.1.0]/films.taxi",
             "content": "model Film {\n  title : Title inherits String\n}"},
            {"name": "openapi.yaml", "language": "openapi", "content": "not taxi"}
         ]"""
         val orbital = fakeOrbital("/api/acme/films/schemas" to (200 to sources))
         try {
            val output = tempdir()
            val result = run(
               "--config", "http://localhost:${orbital.address.port}/api/acme/films/schemas",
               "--output", output.path,
               "--source", "query FindFilms { find { Film[] } }",
            )
            result.exitCode.shouldBe(0)
            output.resolve("types.ts").readText().shouldContain("title: Title")
         } finally {
            orbital.stop(0)
         }
      }

      it("reports an Orbital error response") {
         val orbital = fakeOrbital()
         try {
            val url = "http://localhost:${orbital.address.port}/api/acme/nope/schemas"
            val result = run("--config", url, "--source", "find { Film }")
            result.exitCode.shouldBe(2)
            result.err.shouldContain("Orbital returned HTTP 404 for $url")
         } finally {
            orbital.stop(0)
         }
      }

      it("reports an Orbital it can't reach") {
         val port = ServerSocket(0).use { it.localPort }
         val result = run("--config", "http://localhost:$port/api/acme/films/schemas", "--source", "find { Film }")
         result.exitCode.shouldBe(2)
         result.err.shouldContain("Could not reach Orbital at http://localhost:$port/api/acme/films/schemas: connection refused")
      }

      it("reports an invalid Orbital URL without a stack trace") {
         val result = run("--config", "http://localhost:9022/api/my org/films/schemas", "--source", "find { Film }")
         result.exitCode.shouldBe(2)
         result.err.shouldContain("isn't a valid URL")
      }

      it("rejects a different number of sources and source names") {
         val project = filmsProject()
         val result = run(
            "--config", project.resolve("taxi.conf").path,
            "--source", "find { Film }",
            "--source", "find { Film[] }",
            "--source-name", "src/App.tsx:1:1",
         )
         result.exitCode.shouldBe(2)
         result.err.shouldContain("--source-name was given 1 times, but --source 2 times")
      }
   }
})
