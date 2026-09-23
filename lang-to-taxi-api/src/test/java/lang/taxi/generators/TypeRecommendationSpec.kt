package lang.taxi.generators

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName

class TypeRecommendationSpec : DescribeSpec({

   val debtorCode = MemberRef.FieldRef("com.acme.billing.Debtor", "debtor_code")
   val context = TypeRecommendationContext(
      member = debtorCode,
      name = "debtor_code",
      baseType = PrimitiveType.STRING,
      formatType = "string",
      documentation = "ERP debtor code",
      defaultName = QualifiedName.from("com.acme.billing.debtor.DebtorCode"),
      defaultNamespace = "com.acme.billing"
   )
   val existingType = TypeCandidate(
      type = QualifiedName.from("com.acme.erp.DebtorCode"),
      declareNewType = false,
      inheritsFrom = null,
      matchScore = 90,
      rationale = "name matches",
      recommendedBy = "test"
   )

   describe("the no-op recommender") {
      it("recommends nothing, so generators type members as they always have") {
         NoOpTypeRecommender.recommend(context).shouldBe(TypeRecommendation(selected = null, candidates = emptyList()))
      }
   }

   describe("recommendations") {
      it("must select one of their candidates") {
         shouldThrow<IllegalArgumentException> {
            TypeRecommendation(selected = existingType.copy(matchScore = 50), candidates = listOf(existingType))
         }
      }

      it("may offer candidates without selecting one") {
         val suggestionsOnly = TypeRecommendation(selected = null, candidates = listOf(existingType))
         suggestionsOnly.candidates.shouldBe(listOf(existingType))
      }
   }

   describe("resolving a recommendation") {
      it("keeps the recommender's selection") {
         val alternative = existingType.copy(type = QualifiedName.from("com.acme.erp.CustomerId"), matchScore = 40)
         val recommendation = TypeRecommendation(existingType, listOf(existingType, alternative))
         recommendation.resolve {
            TypeCandidate.generatorDefault(PrimitiveType.STRING.toQualifiedName(), declareNewType = false, baseType = PrimitiveType.STRING)
         }.shouldBe(recommendation)
      }

      it("selects what the generator did when nothing was selected, ahead of the suggestions") {
         val defaulted = TypeCandidate.generatorDefault(PrimitiveType.STRING.toQualifiedName(), declareNewType = false, baseType = PrimitiveType.STRING)
         val resolved = TypeRecommendation(null, listOf(existingType)).resolve { defaulted }
         resolved.selected.shouldBe(defaulted)
         resolved.candidates.shouldBe(listOf(defaulted, existingType))
      }

      it("reports a type declared in the source as certain") {
         val declared = TypeRecommendation.declared(QualifiedName.from("com.acme.erp.DebtorCode"), create = false, baseType = PrimitiveType.STRING)
         declared.selected!!.matchScore.shouldBe(100)
         declared.selected!!.declareNewType.shouldBe(false)
         declared.candidates.shouldBe(listOf(declared.selected))
      }
   }

   describe("candidates") {
      it("declaring a new type needs something to inherit from, and only they have one") {
         shouldThrow<IllegalArgumentException> { existingType.copy(declareNewType = true) }
         shouldThrow<IllegalArgumentException> { existingType.copy(inheritsFrom = PrimitiveType.STRING.toQualifiedName()) }
      }
   }

   describe("naming a type for a member") {
      it("names it under the member's type, from the member's name - the same for every generator") {
         TypeDefinitionHelper.forMember(debtorCode).suggestName()
            .shouldBe(QualifiedName.from("com.acme.billing.debtor.DebtorCode"))
         TypeDefinitionHelper.forMember(MemberRef.OperationParameterRef("com.acme.billing.DebtorsService", "getDebtor", "debtorCode")).suggestName()
            .shouldBe(QualifiedName.from("com.acme.billing.debtorsservice.DebtorCode"))
         debtorCode.memberName.shouldBe("debtor_code")
      }
   }
})
