package lang.taxi.codegen.cli

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import picocli.CommandLine
import java.io.File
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
