package lang.taxi.generators

/**
 * What a generator does with a scalar the source doesn't give a taxi type (a `string`
 * property with no `x-taxi-type`, say), when no [TypeRecommender] selects one either.
 *
 * The Avro generator has always declared a semantic type; the OpenAPI generator does so
 * from 1.73, with [Primitive] available for projects that depend on its earlier output.
 */
enum class UntypedScalarTyping {
   /**
    * A type of its own, named for the member ([TypeDefinitionHelper.forMember]) and
    * inheriting the primitive the source's type maps to: `debtorCode: string` on `Debtor`
    * becomes `type debtor.DebtorCode inherits String`. A type per field is what lets fields
    * be linked across sources.
    */
   SemanticType,

   /**
    * The primitive the source's type maps to (`String`, `Int`...), with no type of its own.
    */
   Primitive
}
