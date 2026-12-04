package lang.taxi.generators.rdf

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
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

   fun import(turtle: String, profile: RdfImportProfile = acmeProfile.copy(defaultNamespace = "qudt"), lock: NameLock? = null) =
      RdfTaxiGenerator(profile, previousLock = lock).generate(PREFIXES + turtle.trimIndent())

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
         result.report.entries(ReportCode.NAMESPACE_DERIVED).single().detail!! shouldContain "last part of the namespace IRI"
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

      it("is numbered when two namespace IRIs would get the same one, the first in IRI order keeping it") {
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
   }

   it("numbers a derived namespace the profile already maps another namespace IRI to") {
      val result = import(
         "<https://other.example/terms/Thing> a owl:Class .",
         acmeProfile.copy(defaultNamespace = "qudt", namespaces = acmeProfile.namespaces + ("https://mapped.example/" to "qudt.terms"))
      )
      result.shouldCompileWithoutErrors()
      result.document.concept("qudt.terms2.Thing")
   }

   describe("the namespace's base") {
      it("is the profile's defaultNamespace, when set") {
         val result = import(bondWithDescription, acmeProfile.copy(defaultNamespace = "acme.vocab"))
         result.shouldCompileWithoutErrors()
         result.document.concept("acme.fi.Bond").members.single().type.qualifiedName shouldBe "acme.vocab.dcterms.Description"
      }

      it("is otherwise the name of the ontology the term belongs to, and the report says so") {
         val result = import(
            """
            <https://ontology.acme.example/shared-vocab/> a owl:Ontology .
            $bondWithDescription
            dcterms:description rdfs:isDefinedBy <https://ontology.acme.example/shared-vocab/> .
            """,
            acmeProfile
         )
         val reported = result.report.entries(ReportCode.NAMESPACE_DERIVED).single()
         reported.taxiName shouldBe "sharedvocab.dcterms"
         reported.detail!! shouldContain "the name of its ontology, shared-vocab"
      }

      it("is numbered when two ontologies would get the same name") {
         val result = import(
            """
            <https://a.example/fi/> a owl:Ontology .
            <https://b.example/fi/> a owl:Ontology .
            <https://a.example/terms/One> a owl:Class ; rdfs:isDefinedBy <https://a.example/fi/> .
            <https://b.example/terms/Two> a owl:Class ; rdfs:isDefinedBy <https://b.example/fi/> .
            """,
            acmeProfile
         )
         result.shouldCompileWithoutErrors()
         result.document.concept("fi.terms.One")
         result.document.concept("fi2.terms.Two")
      }

      it("follows each term's ontology when the files hold several") {
         val result = import(
            """
            <https://ontology.acme.example/fi/> a owl:Ontology .
            <https://ontology.acme.example/party/> a owl:Ontology .
            <https://other.example/roles/Role> a owl:Class ; rdfs:isDefinedBy <https://ontology.acme.example/party/> .
            $bondWithDescription
            """,
            acmeProfile
         )
         result.shouldCompileWithoutErrors()
         // Defined by the party ontology
         result.document.concept("party.roles.Role")
         // Defined by no loaded ontology
         result.document.type("shared.dcterms.Description")
      }
   }

   it("moves a locked term when the profile now maps its namespace") {
      val first = import(bondWithDescription)
      first.document.type("qudt.dcterms.Description")
      val result = import(bondWithDescription, acmeProfile.copy(namespaces = acmeProfile.namespaces + (dcterms to "acme.dc")), lock = first.lock)
      result.shouldCompileWithoutErrors()
      result.document.type("acme.dc.Description")
      result.changes!!.changes.single { it.name == "acme.dc.Description" }.change shouldBe ChangeKind.RENAMED
   }

   it("doesn't keep a name in no namespace from an earlier import's lock file") {
      val oldLock = NameLock(names = listOf(LockedName(dcterms + "description", DeclarationKind.SEMANTIC_TYPE, "Description")))
      val result = import(bondWithDescription, lock = oldLock)
      result.document.type("qudt.dcterms.Description")
      result.changes!!.changes.single { it.name == "qudt.dcterms.Description" }.change shouldBe ChangeKind.RENAMED
   }

   describe("the profile") {
      it("can't use a Taxi keyword in a namespace") {
         shouldThrow<RdfImportException> { RdfImportProfile.parse("defaultNamespace: \"fibo.external\"") }
            .message!! shouldContain "fibo.external"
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
