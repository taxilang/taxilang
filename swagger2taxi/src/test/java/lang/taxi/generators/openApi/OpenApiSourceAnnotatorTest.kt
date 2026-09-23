package lang.taxi.generators.openApi

import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.TaxiDocument
import lang.taxi.compiled
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.LocatedSourceEdit
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SourceEdit
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTOR
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_BY_CODE_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.FILE_NAME
import lang.taxi.generators.openApi.BillingOpenApiSpec.NAMESPACE
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceCodeLanguages
import lang.taxi.sources.SourceLocation
import lang.taxi.types.CompilationUnit
import lang.taxi.types.QualifiedName
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Round trips: generate to find where a member is, annotate the spec there, regenerate,
 * and check the edit reached the taxi.
 */
class OpenApiSourceAnnotatorTest {
   private val annotator = OpenApiSourceAnnotator()
   private val debtorCode = MemberRef.FieldRef(DEBTOR, "debtor_code")

   private val specsByFormat = mapOf("yaml" to BillingOpenApiSpec.yaml, "json" to BillingOpenApiSpec.json)

   /** [test], once per format the annotator handles */
   private fun inEachFormat(name: String, test: (spec: String) -> Unit): List<DynamicTest> =
      specsByFormat.map { (format, spec) -> dynamicTest("$name ($format)") { test(spec) } }

   private fun generate(spec: String): GeneratedTaxiCode =
      TaxiGenerator().generateAsStrings(spec, NAMESPACE, GeneratorOptions(sourceFileName = FILE_NAME))

   private fun locationOf(spec: String, member: MemberRef): CompilationUnit =
      generate(spec).sourceMap.locationOf(member) ?: error("$member has no location")

   private fun document(spec: String) = SourceCode(FILE_NAME, spec, language = SourceCodeLanguages.OAS)

   /** Applies [edit] to [member] in [spec], returning the rewritten spec and the edits that weren't applied */
   private fun annotate(spec: String, member: MemberRef, edit: SourceEdit): Pair<String, Map<LocatedSourceEdit, String>> {
      val result = annotator.apply(document(spec), listOf(LocatedSourceEdit(locationOf(spec, member), edit)))
      return result.document.content to result.notApplied
   }

   /**
    * Annotates and regenerates, failing if the edit wasn't applied. [existingTaxi]
    * declares the types an edit with `create = false` imports.
    */
   private fun annotateAndRegenerate(
      spec: String,
      member: MemberRef,
      edit: SourceEdit,
      @Language("taxi") existingTaxi: String = ""
   ): Pair<String, TaxiDocument> {
      val (annotated, notApplied) = annotate(spec, member, edit)
      notApplied.shouldBeEmpty()
      return annotated to (generate(annotated).taxi + existingTaxi).compiled()
   }

   @Test
   fun `annotates openapi specs`() {
      annotator.language.shouldBe(SourceCodeLanguages.OAS)
      annotator.canApply(SourceEdit.SetType(QualifiedName.from("com.acme.Foo"), create = true)).shouldBe(true)
      annotator.canApply(SourceEdit.SetDescription("Foo")).shouldBe(true)
   }

   @TestFactory
   fun `setting a property's type writes x-taxi-type, which the generator reads back`() =
      inEachFormat("x-taxi-type round trip") { spec ->
         val (annotated, regenerated) = annotateAndRegenerate(
            spec,
            debtorCode,
            SourceEdit.SetType(QualifiedName.from("com.acme.DebtorCode"), create = true)
         )
         regenerated.objectType(DEBTOR).field("debtor_code").type.qualifiedName.shouldBe("com.acme.DebtorCode")
         regenerated.objectType("com.acme.DebtorCode").inheritsFrom.single().qualifiedName.shouldBe("lang.taxi.String")
         annotated.shouldContain("x-taxi-type")
      }

   @Test
   fun `the annotated spec keeps its format`() {
      val (yaml, _) = annotate(BillingOpenApiSpec.yaml, debtorCode, SourceEdit.SetDescription("x"))
      yaml.shouldStartWith("openapi:")
      yaml.shouldContain("- url: http://billing.acme.com/api")

      val (json, _) = annotate(BillingOpenApiSpec.json, debtorCode, SourceEdit.SetDescription("x"))
      json.shouldStartWith("{")
   }

   @Test
   fun `setting the type of a referenced parameter annotates the component it references`() {
      val region = MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", "region")
      val (annotated, regenerated) = annotateAndRegenerate(
         BillingOpenApiSpec.yaml,
         region,
         SourceEdit.SetType(QualifiedName.from("com.acme.Region"), create = false),
         existingTaxi = "namespace com.acme { type Region inherits String }"
      )
      regenerated.service(DEBTORS_BY_CODE_SERVICE).operation("getDebtor")
         .parameters.single { it.name == "region" }.type.qualifiedName.shouldBe("com.acme.Region")
      annotated.shouldContain("name: com.acme.Region")
   }

   @Test
   fun `setting a type replaces an earlier x-taxi-type outright`() {
      val (first, _) = annotate(BillingOpenApiSpec.yaml, debtorCode, SourceEdit.SetType(QualifiedName.from("com.acme.First"), create = true))
      val (_, regenerated) = annotateAndRegenerate(
         first,
         debtorCode,
         SourceEdit.SetType(QualifiedName.from("com.acme.Second"), create = false),
         existingTaxi = "namespace com.acme { type Second inherits String }"
      )
      regenerated.objectType(DEBTOR).field("debtor_code").type.qualifiedName.shouldBe("com.acme.Second")
      regenerated.containsType("com.acme.First").shouldBe(false)
   }

   @TestFactory
   fun `setting a description writes the property's description`() =
      inEachFormat("description round trip") { spec ->
         val (_, regenerated) = annotateAndRegenerate(
            spec,
            debtorCode,
            SourceEdit.SetDescription("The code the ERP knows the debtor by")
         )
         regenerated.objectType(DEBTOR).field("debtor_code").typeDoc.shouldBe("The code the ERP knows the debtor by")
      }

   @Test
   fun `a property that references a component is not annotated`() {
      val address = MemberRef.FieldRef(DEBTOR, "address")
      val (annotated, notApplied) = annotate(BillingOpenApiSpec.yaml, address, SourceEdit.SetType(QualifiedName.from("com.acme.Address"), create = false))
      annotated.shouldBe(BillingOpenApiSpec.yaml)
      notApplied.values.single().shouldContain("#/components/schemas/Address")
   }

   @Test
   fun `a location where no element starts is reported, not written`() {
      val nowhere = LocatedSourceEdit(
         CompilationUnit(document(BillingOpenApiSpec.yaml), SourceLocation(line = 2, char = 2)),
         SourceEdit.SetDescription("x")
      )
      val result = annotator.apply(document(BillingOpenApiSpec.yaml), listOf(nowhere))
      result.document.content.shouldBe(BillingOpenApiSpec.yaml)
      result.notApplied.keys.single().shouldBe(nowhere)
      result.notApplied.values.single().shouldContain("line 2, column 2")
   }

   @Test
   fun `several edits are applied together, each at its position in the document as given`() {
      // Rewriting reshapes the document, so positions recorded before the first edit would be
      // wrong for the second if edits were applied one at a time.
      val spec = BillingOpenApiSpec.yaml
      val edits = listOf(
         LocatedSourceEdit(locationOf(spec, debtorCode), SourceEdit.SetType(QualifiedName.from("com.acme.DebtorCode"), create = true)),
         LocatedSourceEdit(locationOf(spec, MemberRef.FieldRef(DEBTOR, "balance")), SourceEdit.SetType(QualifiedName.from("com.acme.Balance"), create = true)),
         LocatedSourceEdit(locationOf(spec, MemberRef.FieldRef(DEBTOR, "legal_name")), SourceEdit.SetDescription("The registered name, in full")),
      )
      val result = annotator.apply(document(spec), edits)
      result.notApplied.shouldBeEmpty()

      val regenerated = generate(result.document.content).taxi.compiled()
      regenerated.objectType(DEBTOR).field("debtor_code").type.qualifiedName.shouldBe("com.acme.DebtorCode")
      regenerated.objectType(DEBTOR).field("balance").type.qualifiedName.shouldBe("com.acme.Balance")
      regenerated.objectType(DEBTOR).field("legal_name").typeDoc.shouldBe("The registered name, in full")
   }
}
