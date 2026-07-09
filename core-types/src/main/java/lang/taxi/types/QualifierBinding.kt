package lang.taxi.types

import lang.taxi.services.operations.constraints.QualifierAssignment

/**
 * The statically-determined binding path for one qualifier of a qualified
 * leaf (see design-notes/taxi-qualified-values.md §3).
 *
 * Invariant: if a schema compiles, every qualified value has exactly one
 * binding per qualifier. The binding records *which path* provides the
 * qualifier's value - the value itself may be evaluated per instance.
 */
sealed class QualifierBinding {
   abstract val qualifierType: Type

   val qualifierTypeName: QualifiedName
      get() = qualifierType.toQualifiedName()

   /**
    * Tier 1: an explicit assignment in the field's constraint block:
    * name : ProductName(Language = 'en')
    * Also covers model-level assignments at a usage site, where the
    * assignment discharges the model's re-raised obligation:
    * englishDetails : Details(Language = 'en')
    */
   data class ExplicitAssignment(val assignment: QualifierAssignment) : QualifierBinding() {
      override val qualifierType: Type = assignment.qualifierType
   }

   /**
    * Tier 2: exactly one sibling field in the same model body whose type is
    * (or inherits from) the qualifier type:
    * model LocalisedDetails {
    *    language : Language      // <-- provider
    *    name : ProductName
    * }
    */
   data class SiblingProvider(
      override val qualifierType: Type,
      val providerFieldName: String
   ) : QualifierBinding()

   /**
    * Tier 3: the enclosing model re-raises the obligation via its own
    * 'qualified by' clause; every usage site of the model must discharge it.
    */
   data class ModelObligation(override val qualifierType: Type) : QualifierBinding()

   /**
    * The qualifier was permanently bound in an inheritance clause of the
    * leaf's type (or one of its supertypes):
    * type EnglishProductName inherits ProductName(Language = 'en')
    */
   data class InheritedResolution(val assignment: QualifierAssignment) : QualifierBinding() {
      override val qualifierType: Type = assignment.qualifierType
   }
}
