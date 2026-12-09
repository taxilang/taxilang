package lang.taxi.generators.protobuf

import com.squareup.wire.schema.RepoBuilder
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.messages.Severity
import lang.taxi.packages.SourceTranspiler
import lang.taxi.packages.SourcesTypes
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.sources.SourceCode
import org.junit.jupiter.api.Test
import java.nio.file.Paths
import java.util.ServiceLoader

class ProtobufTranspilerTest {
   // Built in memory, so it has no source directory
   private val project = TaxiPackageProject(name = "acme/people", version = "0.1.0")

   private val namesProto = """
      syntax = "proto3";
      package acme.names;

      message Name {
         string first = 1;
         string last = 2;
      }
   """.trimIndent()

   private fun personProto(importPath: String) = """
      syntax = "proto3";
      package acme.people;

      import "$importPath";

      message Person {
         int32 id = 1;
         acme.names.Name name = 2;
      }
   """.trimIndent()

   private fun compile(sources: List<SourceCode>): TaxiDocument {
      val (messages, document) = Compiler(sources).compileWithMessages()
      messages.filter { it.severity == Severity.ERROR }.shouldBeEmpty()
      return document
   }

   /** A file in a project at /project, as the loader passes it */
   private fun onDisk(path: String, content: String) =
      SourceCode("file:///project/$path", content, Paths.get("/project/$path"))

   @Test
   fun `is found on the classpath`() {
      ServiceLoader.load(SourceTranspiler::class.java).map { it::class }.shouldContain(ProtobufTranspiler::class)
   }

   @Test
   fun `converts files given as content, where one imports the other, to taxi that compiles`() {
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            SourceCode("acme/people/person.proto", personProto("acme/names/names.proto")),
            SourceCode("acme/names/names.proto", namesProto),
         )
      )

      result.messages.shouldBeEmpty()
      result.sources.map { it.sourceName }.shouldContainExactly(
         result.sources.indices.map { "GeneratedProtobuf_$it.taxi" }
      )
      val document = compile(result.sources)
      document.model("acme.people.Person").field("name").type.qualifiedName shouldBe "acme.names.Name"
   }

   @Test
   fun `generates the same taxi as converting the schema directly`() {
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            SourceCode("acme/people/person.proto", personProto("acme/names/names.proto")),
            SourceCode("acme/names/names.proto", namesProto),
         )
      )

      val schema = RepoBuilder()
         .add("acme/people/person.proto", personProto("acme/names/names.proto"))
         .add("acme/names/names.proto", namesProto)
         .schema()
      result.sources.map { it.content } shouldBe TaxiGenerator().generate(protobufSchema = schema).taxi
   }

   @Test
   fun `files that aren't proto files are ignored`() {
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(SourceCode("names.proto", namesProto), SourceCode("README.md", "# Not a proto file"))
      )

      result.messages.shouldBeEmpty()
      compile(result.sources).model("acme.names.Name")
   }

   @Test
   fun `with both keys, files matched only by the older key are imported by their path from the project root`() {
      val project = TaxiPackageProject(
         name = "acme/people",
         version = "0.1.0",
         taxiConfFile = Paths.get("/project/taxi.conf"),
         additionalSources = mapOf(
            SourcesTypes.PROTOBUF to "src/proto/**/*.proto",
            SourcesTypes.PROTOBUF_LEGACY to "legacy/**/*.proto"
         )
      )
      val nicknameProto = """
         syntax = "proto3";
         package acme.other;

         message Nickname {
            string value = 1;
         }
      """.trimIndent()
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            onDisk("src/proto/person.proto", personProto("legacy/acme/names.proto")),
            onDisk("legacy/acme/names.proto", namesProto),
            // Same file name as the one above, in another directory
            onDisk("legacy/other/names.proto", nicknameProto),
         )
      )

      result.messages.shouldBeEmpty()
      val document = compile(result.sources)
      document.model("acme.people.Person").field("name").type.qualifiedName shouldBe "acme.names.Name"
      document.model("acme.other.Nickname")
   }

   @Test
   fun `with the current key, imports are relative to the directory the pattern starts from`() {
      val project = TaxiPackageProject(
         name = "acme/people",
         version = "0.1.0",
         taxiConfFile = Paths.get("/project/taxi.conf"),
         additionalSources = mapOf(SourcesTypes.PROTOBUF to "src/proto/**/*.proto")
      )
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            onDisk("src/proto/acme/people/person.proto", personProto("acme/names/names.proto")),
            onDisk("src/proto/acme/names/names.proto", namesProto),
         )
      )

      result.messages.shouldBeEmpty()
      compile(result.sources).model("acme.people.Person")
   }

   @Test
   fun `with the current key and files in one directory, a file is imported by its name`() {
      val project = TaxiPackageProject(
         name = "acme/people",
         version = "0.1.0",
         taxiConfFile = Paths.get("/project/taxi.conf"),
         additionalSources = mapOf(SourcesTypes.PROTOBUF to "proto/*.proto")
      )
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            onDisk("proto/person.proto", personProto("names.proto")),
            onDisk("proto/names.proto", namesProto),
         )
      )

      result.messages.shouldBeEmpty()
      compile(result.sources).model("acme.people.Person")
   }

   @Test
   fun `with the older key, imports are relative to the project root`() {
      val project = TaxiPackageProject(
         name = "acme/people",
         version = "0.1.0",
         taxiConfFile = Paths.get("/project/taxi.conf"),
         additionalSources = mapOf(SourcesTypes.PROTOBUF_LEGACY to "proto/src/**/*.proto")
      )
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            onDisk("proto/src/person.proto", personProto("proto/src/acme/names.proto")),
            onDisk("proto/src/acme/names.proto", namesProto),
         )
      )

      result.messages.shouldBeEmpty()
      compile(result.sources).model("acme.people.Person")
   }

   @Test
   fun `a file that can't be parsed gives an error on that file rather than throwing`() {
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            SourceCode("names.proto", namesProto),
            SourceCode("broken.proto", "message Broken { string name = }"),
         )
      )

      result.sources.shouldBeEmpty()
      val error = result.messages.single()
      error.sourceName shouldBe "broken.proto"
      error.severity shouldBe Severity.ERROR
      error.detailMessage.shouldContain("broken.proto")
   }

   @Test
   fun `an import that can't be found gives an error on the importing file`() {
      val result = ProtobufTranspiler().transpile(
         project,
         listOf(
            SourceCode("names.proto", namesProto),
            SourceCode("person.proto", personProto("missing.proto")),
         )
      )

      result.sources.shouldBeEmpty()
      val error = result.messages.single()
      error.sourceName shouldBe "person.proto"
      error.severity shouldBe Severity.ERROR
      error.detailMessage.shouldContain("missing.proto")
   }
}
