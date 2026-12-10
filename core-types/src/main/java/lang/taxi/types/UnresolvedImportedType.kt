package lang.taxi.types

import lang.taxi.types.PrimitiveType.Companion.INHERITS_FROM_ANY

/**
 * Represents an import which has not been resolved, and no definition
 * has yet been discovered.
 *
 * This is typically produced as a marker class for code-gen tooling, rather than
 * from within the compiler itself.
 *
 * (eg., from with the Java annotation frameworks that wish to make reference
 * to an import that needs to be generated, but without having to fetch the
 * type directly, which is not required at codegen time)
 *
 */
class UnresolvedImportedType(override val qualifiedName: String) : Type {
   override val formatAndZoneOffset: FormatsAndZoneOffset?= null
   override val compilationUnits: List<CompilationUnit>
      get() = TODO("Not yet implemented")
   override val inheritsFrom: List<Type> = INHERITS_FROM_ANY
   override val allInheritedTypes = emptySet<Type>()
   override val format: List<String> = emptyList()
   override val inheritsFromPrimitive: kotlin.Boolean
      get() = TODO("Not yet implemented")
   override val basePrimitive: lang.taxi.types.PrimitiveType?
      get() = TODO("Not yet implemented")
   override val definitionHash: kotlin.String?
      get() = TODO("Not yet implemented")
//   override val calculation: lang.taxi.types.Formula?
//      get() = TODO("Not yet implemented")
   override val offset: Int? = null
   override val typeDoc: String?
      get() = TODO("Not yet implemented")
   override val typeKind: TypeKind?
      get() = TODO("Not yet implemented")

   // Not currently implemented, but could be in the future
   override val annotations: List<lang.taxi.types.Annotation> = emptyList()


}

/**
 * A name a generated model says it satisfies, when the generator can't tell what the name is.
 *
 * A model can satisfy concepts and relationships: `model Bond satisfies fibo.CorporateBond, fibo.isIssuedBy`.
 * A generator reading a name such as `fibo.isIssuedBy` from a spec doesn't load the schema that
 * declares it, so it can't build a [Concept] or a [lang.taxi.ontology.Relationship]. It holds the
 * name in one of these instead, and the name is written into the generated Taxi as is.
 * The compiler resolves it when that Taxi is compiled, and reports a name that isn't a concept
 * or a relationship.
 *
 * Like [UnresolvedImportedType], this is made by code-gen tooling, never by the compiler.
 * It has no source of its own, so it has no compilation units.
 */
data class UnresolvedImportedToken(override val qualifiedName: String) : ImportableToken {
   override val compilationUnits: List<CompilationUnit> = emptyList()
}
