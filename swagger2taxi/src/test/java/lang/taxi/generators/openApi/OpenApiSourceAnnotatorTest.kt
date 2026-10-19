package lang.taxi.generators.openApi

import io.kotest.matchers.maps.shouldBeEmpty
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import lang.taxi.TaxiDocument
import lang.taxi.compiled
import lang.taxi.generators.GeneratedTaxiCode
import lang.taxi.generators.LocatedSourceEdit
import lang.taxi.generators.MemberRef
import lang.taxi.generators.SourceEdit
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTOR
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_BY_CODE_SERVICE
import lang.taxi.generators.openApi.BillingOpenApiSpec.DEBTORS_SERVICE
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
      annotator.canApply(SourceEdit.SetAnnotations(listOf("@Id"))).shouldBe(true)
      annotator.canApply(SourceEdit.AddAnnotation("@Id")).shouldBe(true)
      annotator.canApply(SourceEdit.RemoveAnnotation("Id")).shouldBe(true)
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

   @TestFactory
   fun `setting a property's annotations writes x-taxi-annotations, which the generator reads back`() =
      inEachFormat("x-taxi-annotations round trip") { spec ->
         // Before: no annotations on the field
         generate(spec).taxi.compiled().objectType(DEBTOR).field("debtor_code").annotations.shouldBeEmpty()

         val (annotated, regenerated) = annotateAndRegenerate(
            spec,
            debtorCode,
            SourceEdit.SetAnnotations(listOf("@Id", "@Cache(ttl = 30)"))
         )
         annotated.shouldContain("x-taxi-annotations")
         val field = regenerated.objectType(DEBTOR).field("debtor_code")
         field.annotations.map { it.name }.shouldContainExactly("Id", "Cache")
         field.annotations.last().parameters.shouldBe(mapOf("ttl" to 30))
         generate(annotated).concatenatedSource.shouldContain(Regex("""@Id\s+@Cache\(ttl = 30\)\s+debtor_code :"""))
      }

   @Test
   fun `setting a model's annotations writes x-taxi-annotations on its component schema`() {
      val (_, regenerated) = annotateAndRegenerate(
         BillingOpenApiSpec.yaml,
         MemberRef.TypeRef(DEBTOR),
         SourceEdit.SetAnnotations(listOf("@Entity"))
      )
      regenerated.objectType(DEBTOR).annotations.map { it.name }.shouldContainExactly("Entity")
   }

   @Test
   fun `setting annotations replaces the earlier ones outright, and an empty list removes them`() {
      val (first, _) = annotate(BillingOpenApiSpec.yaml, debtorCode, SourceEdit.SetAnnotations(listOf("@First", "@Second")))
      val (second, replaced) = annotateAndRegenerate(first, debtorCode, SourceEdit.SetAnnotations(listOf("@Third")))
      replaced.objectType(DEBTOR).field("debtor_code").annotations.map { it.name }.shouldContainExactly("Third")

      val (removed, regenerated) = annotateAndRegenerate(second, debtorCode, SourceEdit.SetAnnotations(emptyList()))
      regenerated.objectType(DEBTOR).field("debtor_code").annotations.shouldBeEmpty()
      removed.shouldNotContain("x-taxi-annotations")
   }

   @Test
   fun `annotations on a property that references a component are not written in OpenAPI 3_0`() {
      val address = MemberRef.FieldRef(DEBTOR, "address")
      val (annotated, notApplied) = annotate(BillingOpenApiSpec.yaml, address, SourceEdit.SetAnnotations(listOf("@Id")))
      annotated.shouldBe(BillingOpenApiSpec.yaml)
      notApplied.values.single().shouldContain("OpenAPI 3.0 ignores annotations written next to a reference")
      notApplied.values.single().shouldContain("allOf: [{ \$ref: '#/components/schemas/Address' }]")
   }

   @Test
   fun `annotations on a property that references a component are written in OpenAPI 3_1`() {
      @Language("yaml")
      val spec31 = """
         openapi: "3.1.0"
         info:
           version: 1.0.0
           title: Billing
         paths: {}
         components:
           schemas:
             Debtor:
               type: object
               properties:
                 address:
                   ${'$'}ref: '#/components/schemas/Address'
             Address:
               type: object
               properties:
                 street:
                   type: string
      """.trimIndent()
      val address = MemberRef.FieldRef(DEBTOR, "address")
      val (_, regenerated) = annotateAndRegenerate(spec31, address, SourceEdit.SetAnnotations(listOf("@Id")))
      val field = regenerated.objectType(DEBTOR).field("address")
      field.annotations.map { it.name }.shouldContainExactly("Id")
      field.type.qualifiedName.shouldBe("$NAMESPACE.Address")

      // Types are still declared by the component, in 3.1 as in 3.0
      val (_, notApplied) = annotate(spec31, address, SourceEdit.SetType(QualifiedName.from("com.acme.Address"), create = false))
      notApplied.values.single().shouldContain("Edit the component instead")
   }

   @TestFactory
   fun `type, description and annotations can be set on one member in one batch`() =
      inEachFormat("batched edits on one member") { spec ->
         val at = locationOf(spec, debtorCode)
         val result = annotator.apply(
            document(spec),
            listOf(
               LocatedSourceEdit(at, SourceEdit.SetType(QualifiedName.from("com.acme.DebtorCode"), create = true)),
               LocatedSourceEdit(at, SourceEdit.SetDescription("The code the ERP knows the debtor by")),
               LocatedSourceEdit(at, SourceEdit.SetAnnotations(listOf("@Id"))),
               LocatedSourceEdit(locationOf(spec, MemberRef.FieldRef(DEBTOR, "balance")), SourceEdit.SetAnnotations(listOf("@Sensitive"))),
            )
         )
         result.notApplied.shouldBeEmpty()

         val regenerated = generate(result.document.content).taxi.compiled()
         val field = regenerated.objectType(DEBTOR).field("debtor_code")
         field.type.qualifiedName.shouldBe("com.acme.DebtorCode")
         field.typeDoc.shouldBe("The code the ERP knows the debtor by")
         field.annotations.map { it.name }.shouldContainExactly("Id")
         regenerated.objectType(DEBTOR).field("balance").annotations.map { it.name }.shouldContainExactly("Sensitive")
      }

   private val getDebtor = MemberRef.OperationRef(DEBTORS_BY_CODE_SERVICE, "getDebtor")
   private fun getDebtorParameter(name: String) = MemberRef.OperationParameterRef(DEBTORS_BY_CODE_SERVICE, "getDebtor", name)

   private fun TaxiDocument.getDebtorAnnotations() =
      service(DEBTORS_BY_CODE_SERVICE).operation("getDebtor").annotations.map { it.qualifiedName }

   private fun TaxiDocument.getDebtorParameterAnnotations(name: String) =
      service(DEBTORS_BY_CODE_SERVICE).operation("getDebtor").parameters.single { it.name == name }.annotations.map { it.qualifiedName }

   /** Applies [edits] together, each at the location of its member, failing if any wasn't applied */
   private fun applyAll(spec: String, vararg edits: Pair<MemberRef, SourceEdit>): String {
      val result = annotator.apply(document(spec), edits.map { (member, edit) -> LocatedSourceEdit(locationOf(spec, member), edit) })
      result.notApplied.shouldBeEmpty()
      return result.document.content
   }

   @TestFactory
   fun `setting an operation's annotations writes x-taxi-annotations on the operation`() =
      inEachFormat("operation annotations round trip") { spec ->
         val (annotated, regenerated) = annotateAndRegenerate(spec, getDebtor, SourceEdit.SetAnnotations(listOf("@Cached(ttl = 30)")))
         regenerated.getDebtorAnnotations().shouldContainExactly("taxi.http.HttpOperation", "Cached")
         generate(annotated).concatenatedSource.shouldContain(Regex("""@Cached\(ttl = 30\)\s+operation getDebtor"""))
      }

   @TestFactory
   fun `setting a parameter's annotations writes x-taxi-annotations on the parameter, not its schema`() =
      inEachFormat("parameter annotations round trip") { spec ->
         val annotated = applyAll(
            spec,
            getDebtorParameter("include_archived") to SourceEdit.SetAnnotations(listOf("@Deprecated")),
            // Declared on the path item
            getDebtorParameter("debtorCode") to SourceEdit.SetAnnotations(listOf("@Id")),
         )
         val regenerated = generate(annotated)
         regenerated.messages.shouldBeEmpty()
         val compiled = regenerated.taxi.compiled()
         compiled.getDebtorParameterAnnotations("include_archived").shouldContainExactly("taxi.http.QueryVariable", "Deprecated")
         compiled.getDebtorParameterAnnotations("debtorCode").shouldContainExactly("taxi.http.PathVariable", "Id")
         regenerated.concatenatedSource.shouldContain(Regex("""@Id debtorCode : """))
      }

   @Test
   fun `setting the request body's annotations writes x-taxi-annotations on the request body`() {
      val body = MemberRef.OperationParameterRef(DEBTORS_SERVICE, "createDebtor", "anonymousTypeCreateDebtorBody")
      val (annotated, regenerated) = annotateAndRegenerate(BillingOpenApiSpec.yaml, body, SourceEdit.SetAnnotations(listOf("@Audited")))
      regenerated.service(DEBTORS_SERVICE).operation("createDebtor").parameters.single()
         .annotations.map { it.qualifiedName }.shouldContainExactly("taxi.http.RequestBody", "Audited")
      val requestBody = YAMLMapper().readTree(annotated).at("/paths/~1debtors/post/requestBody")
      requestBody.get("x-taxi-annotations").map { it.asText() }.shouldContainExactly("@Audited")
      requestBody.at("/content/application~1json/schema").has("x-taxi-annotations").shouldBe(false)
   }

   @Test
   fun `annotations on a parameter used by reference are not written`() {
      val (annotated, notApplied) = annotate(BillingOpenApiSpec.yaml, getDebtorParameter("region"), SourceEdit.AddAnnotation("@Regional"))
      annotated.shouldBe(BillingOpenApiSpec.yaml)
      notApplied.values.single().shouldContain("used by reference to #/components/parameters/Region")
      notApplied.values.single().shouldContain("declare the parameter in the operation")
   }

   @TestFactory
   fun `annotations can be added one at a time, to every kind of member`() =
      inEachFormat("adding annotations") { spec ->
         val annotated = applyAll(
            spec,
            debtorCode to SourceEdit.AddAnnotation("@Id"),
            debtorCode to SourceEdit.AddAnnotation("@Cache(ttl = 30)"),
            MemberRef.TypeRef(DEBTOR) to SourceEdit.AddAnnotation("@Entity"),
            getDebtor to SourceEdit.AddAnnotation("@Cached"),
            getDebtorParameter("debtorCode") to SourceEdit.AddAnnotation("@Id"),
         )
         val regenerated = generate(annotated).taxi.compiled()
         regenerated.objectType(DEBTOR).field("debtor_code").annotations.map { it.name }.shouldContainExactly("Id", "Cache")
         regenerated.objectType(DEBTOR).annotations.map { it.name }.shouldContainExactly("Entity")
         regenerated.getDebtorAnnotations().shouldContainExactly("taxi.http.HttpOperation", "Cached")
         regenerated.getDebtorParameterAnnotations("debtorCode").shouldContainExactly("taxi.http.PathVariable", "Id")
      }

   @Test
   fun `adding an annotation that's already declared replaces it in place`() {
      val first = applyAll(BillingOpenApiSpec.yaml, debtorCode to SourceEdit.SetAnnotations(listOf("@Cache(ttl = 5)", "@Id")))
      val annotated = applyAll(first, debtorCode to SourceEdit.AddAnnotation("@Cache(ttl = 30)"))
      val field = generate(annotated).taxi.compiled().objectType(DEBTOR).field("debtor_code")
      field.annotations.map { it.name }.shouldContainExactly("Cache", "Id")
      field.annotations.first().parameters.shouldBe(mapOf("ttl" to 30))
   }

   @Test
   fun `adding something that isn't a single annotation is reported`() {
      val (_, notApplied) = annotate(BillingOpenApiSpec.yaml, debtorCode, SourceEdit.AddAnnotation("Id"))
      notApplied.values.single().shouldContain("isn't a valid annotation")
      val (_, twoAtOnce) = annotate(BillingOpenApiSpec.yaml, debtorCode, SourceEdit.AddAnnotation("@Id @Cache"))
      twoAtOnce.values.single().shouldContain("should be a single annotation")
   }

   @TestFactory
   fun `annotations can be removed one at a time, by name`() =
      inEachFormat("removing annotations") { spec ->
         val declared = applyAll(
            spec,
            debtorCode to SourceEdit.SetAnnotations(listOf("@com.acme.Id @Cache(ttl = 30)", "@Indexed")),
            getDebtor to SourceEdit.SetAnnotations(listOf("@Cached")),
            getDebtorParameter("include_archived") to SourceEdit.SetAnnotations(listOf("@Deprecated")),
         )
         val removed = applyAll(
            declared,
            // A name without a namespace matches the qualified one declared
            debtorCode to SourceEdit.RemoveAnnotation("Id"),
            debtorCode to SourceEdit.RemoveAnnotation("@Indexed"),
            getDebtor to SourceEdit.RemoveAnnotation("Cached"),
            getDebtorParameter("include_archived") to SourceEdit.RemoveAnnotation("Deprecated"),
         )
         val regenerated = generate(removed).taxi.compiled()
         // Taken out of an entry that held two, keeping the other
         regenerated.objectType(DEBTOR).field("debtor_code").annotations.map { it.name }.shouldContainExactly("Cache")
         regenerated.getDebtorAnnotations().shouldContainExactly("taxi.http.HttpOperation")
         regenerated.getDebtorParameterAnnotations("include_archived").shouldContainExactly("taxi.http.QueryVariable")
      }

   @Test
   fun `removing the last declared annotation removes the key`() {
      val declared = applyAll(BillingOpenApiSpec.yaml, getDebtor to SourceEdit.AddAnnotation("@Cached"))
      applyAll(declared, getDebtor to SourceEdit.RemoveAnnotation("Cached")).shouldNotContain("x-taxi-annotations")
   }

   @Test
   fun `removing an annotation that isn't declared is reported, including one the generator writes`() {
      val (annotated, notApplied) = annotate(BillingOpenApiSpec.yaml, getDebtor, SourceEdit.RemoveAnnotation("taxi.http.HttpOperation"))
      annotated.shouldBe(BillingOpenApiSpec.yaml)
      notApplied.values.single().shouldContain("No annotation @taxi.http.HttpOperation is declared")
      notApplied.values.single().shouldContain("written by the generator from the rest of the spec")

      val declared = applyAll(BillingOpenApiSpec.yaml, debtorCode to SourceEdit.AddAnnotation("@com.acme.Id"))
      val (_, otherNamespace) = annotate(declared, debtorCode, SourceEdit.RemoveAnnotation("com.other.Id"))
      otherNamespace.values.single().shouldContain("No annotation @com.other.Id is declared")
   }

   @TestFactory
   fun `adding and removing annotations mix with setting the type in one batch`() =
      inEachFormat("mixed batch") { spec ->
         val annotated = applyAll(
            spec,
            debtorCode to SourceEdit.AddAnnotation("@Id"),
            debtorCode to SourceEdit.SetType(QualifiedName.from("com.acme.DebtorCode"), create = true),
            debtorCode to SourceEdit.AddAnnotation("@Cache"),
            debtorCode to SourceEdit.RemoveAnnotation("Id"),
            debtorCode to SourceEdit.AddAnnotation("@Indexed"),
            debtorCode to SourceEdit.SetDescription("The code the ERP knows the debtor by"),
         )
         val field = generate(annotated).taxi.compiled().objectType(DEBTOR).field("debtor_code")
         field.type.qualifiedName.shouldBe("com.acme.DebtorCode")
         field.typeDoc.shouldBe("The code the ERP knows the debtor by")
         field.annotations.map { it.name }.shouldContainExactly("Cache", "Indexed")
      }

   @Test
   fun `a batch applies the edits it can and reports the rest`() {
      val spec = BillingOpenApiSpec.yaml
      val removeMissing = LocatedSourceEdit(locationOf(spec, debtorCode), SourceEdit.RemoveAnnotation("Missing"))
      val result = annotator.apply(
         document(spec),
         listOf(LocatedSourceEdit(locationOf(spec, debtorCode), SourceEdit.AddAnnotation("@Id")), removeMissing)
      )
      result.notApplied.keys.single().shouldBe(removeMissing)
      generate(result.document.content).taxi.compiled().objectType(DEBTOR).field("debtor_code")
         .annotations.map { it.name }.shouldContainExactly("Id")
   }
}
