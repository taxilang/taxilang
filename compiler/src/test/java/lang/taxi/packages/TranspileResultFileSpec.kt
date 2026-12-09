package lang.taxi.packages

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import lang.taxi.CompilationMessage
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SourceMap
import lang.taxi.messages.Severity
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit
import java.nio.file.Files

class TranspileResultFileSpec : DescribeSpec({
   val root = Files.createTempDirectory("transpile-result-file").toRealPath()
   val withPath = SourceCode("orders.avsc", "{}", root.resolve("avro/orders.avsc"), "Avro")
   val withoutPath = SourceCode("Orders.taxi", "model Order {}")
   val unit = CompilationUnit(withPath, SourceLocation(3, 7))
   val result = TranspileResult(
      sources = listOf(withPath, withoutPath),
      messages = listOf(
         CompilationMessage(1, 2, "Everything", "orders.avsc", Severity.WARNING, "some-code"),
         CompilationMessage(4, 5, "Nothing else"),
      ),
      sourceMap = SourceMap(
         mapOf("acme.Order" to listOf("orders.avsc")),
         mapOf("acme.OrderService" to listOf("orders.avsc", "more.avsc")),
         listOf(
            MemberRef.TypeRef("acme.Order"),
            MemberRef.FieldRef("acme.Order", "id"),
            MemberRef.ServiceRef("acme.OrderService"),
            MemberRef.OperationRef("acme.OrderService", "find"),
            MemberRef.OperationParameterRef("acme.OrderService", "find", "id"),
            MemberRef.OperationReturnRef("acme.OrderService", "find"),
         ).associateWith { unit }
      ),
      stateFiles = listOf(StateFile(root.resolve("avro/orders.lock"), "locked")),
      reportedWarnings = mapOf("Orders.taxi" to setOf("a", "b")),
   )

   it("reads back every part of what it wrote") {
      val written = TranspileResultFile.write(result, root, "the-key")

      TranspileResultFile.read(written, root, "the-key") shouldBe result
   }

   it("reads nothing when the file was kept for another key") {
      val written = TranspileResultFile.write(result, root, "the-key")

      TranspileResultFile.read(written, root, "another-key").shouldBeNull()
   }

   it("doesn't write a path outside the project") {
      val outside = result.copy(stateFiles = listOf(StateFile(root.resolveSibling("elsewhere.lock"), "")))

      shouldThrow<IllegalArgumentException> { TranspileResultFile.write(outside, root, "the-key") }
         .message shouldBe "${root.resolveSibling("elsewhere.lock")} is outside the project"
   }

   it("doesn't read a path outside the project") {
      val written = TranspileResultFile.write(result, root, "the-key")
         .replace("\"path\":\"avro/orders.lock\"", "\"path\":\"../elsewhere.lock\"")

      shouldThrow<IllegalArgumentException> { TranspileResultFile.read(written, root, "the-key") }
         .message shouldBe "../elsewhere.lock is outside the project"
   }

   describe("doesn't read a file") {
      val written = TranspileResultFile.write(result, root, "the-key")

      it("missing a field") {
         listOf(
            "\"line\":1,",
            "\"message\":\"Everything\",",
            "\"kind\":\"type\",",
            "\"reportedWarnings\":{\"Orders.taxi\":[\"a\",\"b\"]}",
         ).forEach { field ->
            val missing = written.replaceFirst(field, "").replace(",}", "}")
            (missing == written) shouldBe false
            shouldThrowAny { TranspileResultFile.read(missing, root, "the-key") }
         }
      }

      it("with a field it doesn't know") {
         shouldThrowAny { TranspileResultFile.read(written.replaceFirst("{", "{\"other\":1,"), root, "the-key") }
      }

      it("with a member of an unknown kind") {
         shouldThrowAny { TranspileResultFile.read(written.replaceFirst("\"kind\":\"type\"", "\"kind\":\"other\""), root, "the-key") }
      }

      it("that's cut short") {
         shouldThrowAny { TranspileResultFile.read(written.take(40), root, "the-key") }
      }
   }
})
