package lang.taxi.lsp.linter

import com.winterbe.expekt.should
import lang.taxi.lsp.documentServiceFor
import lang.taxi.types.SourceNames
import org.spekframework.spek2.Spek
import org.spekframework.spek2.style.specification.describe
import java.net.URI

object UnusedImportSpec : Spek({
   describe("unused imports") {
      it("should detect unused imports") {
         val (service, workspaceRoot) = documentServiceFor("test-scenarios/unused-imports")

         val compilationResult = service.compile()
         val source = URI.create(SourceNames.normalize(workspaceRoot.resolve("Country.taxi").toString()))
         val messages = UnusedImport().computeInsightFor(source, compilationResult)
         messages.should.have.size(1)
         messages.first().message.should.equal("Import FirstName is not used in this file")
      }

      // ORB-1268: an import that is only referenced by an annotation (eg., @HttpOperation on a
      // query, operation, service, model or field) was reported as unused, because annotations
      // are parsed as a qualifiedName rather than a typeReference.
      it("should not report imports that are only used by annotations, but still report genuinely unused imports") {
         val (service, workspaceRoot) = documentServiceFor("test-scenarios/unused-imports-annotations")

         val compilationResult = service.compile()
         val source = URI.create(SourceNames.normalize(workspaceRoot.resolve("Person.taxi").toString()))
         val messages = UnusedImport().computeInsightFor(source, compilationResult)
         messages.map { it.message }.should.equal(listOf("Import demo.FirstName is not used in this file"))
      }
   }
})
