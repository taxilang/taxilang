package lang.taxi.lsp.actions

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import lang.taxi.lsp.LspServicesConfig
import lang.taxi.lsp.document
import lang.taxi.lsp.documentServiceFor
import lang.taxi.lsp.documentServiceWithFiles
import lang.taxi.lsp.positionOf
import lang.taxi.lsp.toPosition
import org.eclipse.lsp4j.*

class IntroduceSemanticTypeTest : DescribeSpec({
   describe("Introduce semantic type") {
      val languageServiceConfig = LspServicesConfig(
         codeActionService = CodeActionService(listOf(IntroduceSemanticType()))
      )
      it("should offer introducing semantic type when on the field name of a primitive") {
         val src = """model Person {
               |firstName : String
               |}
            """
          val (service, workspacePath) = documentServiceWithFiles(
            tempdir(),
            languageServiceConfig,
            "person.taxi" to src.trimMargin()
         )

          val position = src.positionOf("firstName :").toPosition()
         val actions = service.codeAction(
            CodeActionParams(
               workspacePath.document("person.taxi"),

                Range(position,position),
               CodeActionContext(emptyList())
            )
         ).get()
         actions.shouldHaveSize(1)
         val action = actions.single().right
         action.title.shouldBe(IntroduceSemanticType.TITLE)
         val edits = action.edit.changes.values.single()
         edits.shouldHaveSize(2)
      }

      it("should keep the rest of the field when replacing its type") {
         val src = """model Contact {
               |email : String? satisfies Person::EmailAddress
               |}
            """.trimMargin()
         val (service, workspacePath) = documentServiceWithFiles(
            tempdir(),
            languageServiceConfig,
            "contact.taxi" to src
         )

         // Inside the field's name, as it would be in an editor
         val position = src.positionOf("email :").let { (line, char) -> Position(line, char + 1) }
         val actions = service.codeAction(
            CodeActionParams(
               workspacePath.document("contact.taxi"),
               Range(position, position),
               CodeActionContext(emptyList())
            )
         ).get()
         val edits = actions.single().right.edit.changes.values.single()
         val (line, char) = src.positionOf("String?")
         edits.single { it.newText == "Email" }.range.shouldBe(Range(Position(line, char), Position(line, char + "String".length)))
      }
   }
})
