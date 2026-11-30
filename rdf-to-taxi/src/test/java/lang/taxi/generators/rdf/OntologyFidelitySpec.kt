package lang.taxi.generators.rdf

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.string.shouldContain
import lang.taxi.TaxiDocument
import lang.taxi.types.ConceptRestriction

/**
 * The checks RealOntologiesSpec runs against FIBO and QUDT (M-01 and M-02) catch what they're meant to.
 */
class OntologyFidelitySpec : DescribeSpec({
   val turtle = """
      fi:Party a owl:Class .
      fi:Person a owl:Class ; rdfs:subClassOf fi:Party .
      fi:isPlayedBy a owl:ObjectProperty ; rdfs:range fi:Party .
      fi:Employee a owl:Class ; rdfs:subClassOf
          [ a owl:Restriction ; owl:onProperty fi:isPlayedBy ; owl:someValuesFrom fi:Person ] .
   """
   val model by lazy { OntologyGraph.load(listOf(RdfSource("source.ttl", PREFIXES + turtle.trimIndent()))).model }

   it("M-01 passes an import that only says what the ontology says") {
      OntologyFidelity(model, importTurtle(turtle)).nothingInvented().shouldBeEmpty()
   }

   it("M-01 catches an owl:someValuesFrom read as a narrowing") {
      val result = importTurtle(turtle)
      val employee = result.document.concept("acme.fi.Employee")
      employee.definition = employee.definition!!.copy(
         participations = emptyList(),
         restrictions = listOf(ConceptRestriction(result.document.relationship("acme.fi.isPlayedBy"), result.document.concept("acme.fi.Person")))
      )
      val problems = OntologyFidelity(model, result).nothingInvented()
      problems.joinToString("\n") shouldContain "narrows acme.fi.isPlayedBy to ${fi("Person")}, which no rdfs:range or owl:allValuesFrom says"
      problems.joinToString("\n") shouldContain "narrows acme.fi.isPlayedBy to exactly one, but nothing says there's at most one"
   }

   it("M-02 catches an object property that wasn't imported") {
      val result = importTurtle(turtle)
      val withoutRelationships = result.copy(document = TaxiDocument(result.document.types, emptySet(), relationships = emptySet()))
      OntologyFidelity(model, withoutRelationships).nothingBlocked().shouldContainExactly("object property ${fi("isPlayedBy")} isn't imported")
   }
})
