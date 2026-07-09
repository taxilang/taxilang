package lang.taxi.types

import lang.taxi.services.operations.constraints.QualifierAssignment

/**
 * Records how one qualifier of a qualified value gets its value. In a compiled
 * schema every qualified value has exactly one of these per qualifier: it says
 * *where* the value comes from, not what the value is (that can vary per record).
 */
sealed class QualifierBinding {
   abstract val qualifierType: Type

   val qualifierTypeName: QualifiedName
      get() = qualifierType.toQualifiedName()

   /**
    * The value is assigned explicitly in the field's constraint block:
    *    name : ProductName(Language = 'en')
    * This also covers a model-level assignment at a usage site, which supplies the
    * value a nested model asked for:
    *    englishDetails : Details(Language = 'en')
    */
   data class ExplicitAssignment(val assignment: QualifierAssignment) : QualifierBinding() {
      override val qualifierType: Type = assignment.qualifierType
   }

   /**
    * Exactly one sibling field in the same model has the qualifier's type, so its
    * value is used:
    *    model LocalisedDetails {
    *       language : Language      // supplies Language
    *       name : ProductName
    *    }
    */
   data class SiblingProvider(
      override val qualifierType: Type,
      val providerFieldName: String
   ) : QualifierBinding()

   /**
    * The enclosing model re-declares the qualifier in its own 'qualified by'
    * clause, passing the requirement on to wherever the model is used.
    */
   data class ModelObligation(override val qualifierType: Type) : QualifierBinding()

   /**
    * The qualifier was already resolved to a fixed value in an inherits clause of
    * the value's type (or one of its supertypes):
    *    type EnglishProductName inherits ProductName(Language = 'en')
    */
   data class InheritedResolution(val assignment: QualifierAssignment) : QualifierBinding() {
      override val qualifierType: Type = assignment.qualifierType
   }
}
