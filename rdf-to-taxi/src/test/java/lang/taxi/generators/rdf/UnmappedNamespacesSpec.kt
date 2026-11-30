package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Terms whose IRI the profile's `namespaces` doesn't map are written in a namespace of their own,
 * `<base>.<vocabulary>`, never in no namespace.
 */
class UnmappedNamespacesSpec : DescribeSpec({
   val dcterms = "http://purl.org/dc/terms/"

   /**
    * A concept in a mapped namespace with a member from Dublin Core, which the profile doesn't map.
    */
   val bondWithDescription = """
      @prefix dcterms: <http://purl.org/dc/terms/> .
      fi:Bond a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty dcterms:description ; owl:maxCardinality 1 ] .
      dcterms:description a owl:DatatypeProperty ; rdfs:range xsd:string .
   """

   fun import(
      turtle: String,
      profile: RdfImportProfile = acmeProfile,
      packageName: String? = "taxonomies/qudt",
      lock: NameLock? = null
   ): RdfImportResult = RdfTaxiGenerator(profile, previousLock = lock, packageName = packageName).generate(PREFIXES + turtle.trimIndent())

   fun turtleSource(name: String, turtle: String) = RdfSource(name, PREFIXES + turtle.trimIndent())

   describe("the namespace's vocabulary part") {
      it("is the prefix the source files declare for the namespace IRI") {
         val result = import(bondWithDescription)
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.Bond").members.single().type.qualifiedName shouldBe "qudt.dcterms.Description"
         val reported = result.report.entries(ReportCode.NAMESPACE_DERIVED).single()
         reported.iris shouldBe listOf(dcterms)
         reported.taxiName shouldBe "qudt.dcterms"
         reported.detail!! shouldContain "dcterms:"
      }

      it("is the last part of the namespace IRI, lower case, when no prefix is declared") {
         val result = import("<https://other.example/Vocab-Terms/Thing> a owl:Class .")
         result.shouldCompileWithoutErrors()
         result.document.concept("qudt.vocabterms.Thing")
         result.report.entries(ReportCode.NAMESPACE_DERIVED).single().detail!! shouldContain "no prefix"
      }

      it("is the prefix most source files declare, or the first alphabetically when they're tied") {
         val thing = "<https://other.example/terms/Thing> a owl:Class ."
         fun importFiles(vararg prefixes: String) = RdfTaxiGenerator(acmeProfile, packageName = "acme/vocab").generate(
            prefixes.mapIndexed { index, prefix -> turtleSource("file$index.ttl", "@prefix $prefix: <https://other.example/terms/> .\n$thing") }
         )
         importFiles("dc", "dct", "dct").document.concept("vocab.dct.Thing")
         importFiles("zz", "aa").document.concept("vocab.aa.Thing")
      }

      it("gets a _ suffix when it's a Taxi keyword") {
         val result = import(
            """
            @prefix external: <https://other.example/external/> .
            external:Thing a owl:Class .
            """
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("qudt.external_.Thing")
      }

      it("is numbered when two namespace IRIs would get the same namespace, the first in IRI order keeping it") {
         val result = import(
            """
            <https://b.example/terms/Second> a owl:Class .
            <https://a.example/terms/First> a owl:Class .
            """
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("qudt.terms.First")
         result.document.concept("qudt.terms2.Second")
      }

      it("is numbered when the profile maps another ontology to the namespace it would get") {
         val result = import(bondWithDescription, acmeProfile.copy(namespaces = acmeProfile.namespaces + ("https://other.example/" to "qudt.dcterms")))
         result.report.entries(ReportCode.NAMESPACE_DERIVED).single().taxiName shouldBe "qudt.dcterms2"
      }
   }

   describe("the namespace's base") {
      it("is the profile's defaultNamespace, when set") {
         val result = import(bondWithDescription, acmeProfile.copy(defaultNamespace = "acme.vocab"))
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.Bond").members.single().type.qualifiedName shouldBe "acme.vocab.dcterms.Description"
      }

      it("is the name of the package the import is written into, eg: qudt for taxonomies/qudt") {
         import(bondWithDescription, packageName = "taxonomies/qudt").report.entries(ReportCode.NAMESPACE_DERIVED).single().taxiName shouldBe "qudt.dcterms"
      }

      it("is the profile's defaultPackage when the caller doesn't give a package") {
         val result = import(bondWithDescription, acmeProfile.copy(defaultPackage = "acme/shared-vocab"), packageName = null)
         result.report.entries(ReportCode.NAMESPACE_DERIVED).single().taxiName shouldBe "sharedvocab.dcterms"
      }

      it("is an error when there's nothing to build it from") {
         val error = shouldThrow<RdfImportException> {
            import(
               """
               <https://ontology.acme.example/fi/> a owl:Ontology .
               <https://ontology.acme.example/party/> a owl:Ontology .
               $bondWithDescription
               """,
               packageName = null
            )
         }
         error.message!! shouldContain dcterms
         error.message!! shouldContain "defaultNamespace"
      }

      it("isn't needed when the profile maps every term") {
         import("fi:Bond a owl:Class .", packageName = null).document.concept("acme.fi.Bond")
      }
   }

   describe("the lock file") {
      it("records each namespace chosen, and a later import keeps it, even if the prefix changes") {
         val first = import(bondWithDescription)
         first.lock.namespaces shouldBe mapOf(dcterms to "qudt.dcterms")

         val second = import(
            """
            @prefix dc: <http://purl.org/dc/terms/> .
            fi:Bond a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty dc:description ; owl:maxCardinality 1 ] .
            dc:description a owl:DatatypeProperty ; rdfs:range xsd:string .
            dc:title a owl:DatatypeProperty ; rdfs:range xsd:string .
            """,
            lock = first.lock
         )
         second.document.type("qudt.dcterms.Title")
         second.report.entries(ReportCode.NAMESPACE_DERIVED).single().detail shouldBe "kept from the lock file"
         second.changes!!.breaking shouldBe false
      }

      it("doesn't keep a name in no namespace from an earlier import") {
         val oldLock = NameLock(names = listOf(LockedName(dcterms + "description", DeclarationKind.SEMANTIC_TYPE, "Description")))
         val result = import(bondWithDescription, lock = oldLock)
         result.document.type("qudt.dcterms.Description")
         result.changes!!.changes.map { it.change to it.name }.shouldContainExactly(
            ChangeKind.ADDED to "acme.fi.Bond",
            ChangeKind.RENAMED to "qudt.dcterms.Description"
         )
      }
   }

   describe("the profile") {
      it("can't use a Taxi keyword in a namespace") {
         shouldThrow<RdfImportException> { RdfImportProfile.parse("defaultNamespace: \"fibo.external\"") }
            .message!! shouldContain "\"external\""
         shouldThrow<RdfImportException> { RdfImportProfile.parse("namespaces { \"https://ontology.acme.example/fi/\": \"acme.enum\" }") }
            .message!! shouldContain "https://ontology.acme.example/fi/"
      }

      it("can't use characters a name can't have in a namespace") {
         shouldThrow<RdfImportException> { RdfImportProfile(namespaces = mapOf(FI to "acme-fi")) }
            .message!! shouldContain "acme-fi"
         shouldThrow<RdfImportException> { RdfImportProfile(defaultNamespace = "acme..fi") }
      }

      it("accepts namespaces Taxi can read") {
         RdfImportProfile(namespaces = mapOf(FI to "acme.fi_2"), defaultNamespace = "acme.vocab")
      }
   }
})
