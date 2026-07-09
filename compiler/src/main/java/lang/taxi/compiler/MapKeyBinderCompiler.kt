package lang.taxi.compiler

import arrow.core.getOrElse
import lang.taxi.CompilationError
import lang.taxi.TaxiParser
import lang.taxi.TaxiParser.ParameterConstraintContext
import lang.taxi.TaxiParser.TypeReferenceContext
import lang.taxi.accessors.Argument
import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.compiler.fields.FieldCompiler
import lang.taxi.messages.Severity
import lang.taxi.query.ConstraintBuilder
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.types.ArrayType
import lang.taxi.types.MapType
import lang.taxi.types.Type
import lang.taxi.types.effectiveQualifiers
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.tree.ParseTree

/**
 * Compiles map key binders and value constraints for qualified values
 * (design-notes/taxi-qualified-values.md §3.2), taking the sanctioned D1
 * simplification (implementation-plan D1): no generated `key0`-style names.
 *
 * Given a Map-typed field, this:
 *  - declares the key binder - explicitly named (`Map<lang: Language, ...>`) or,
 *    when the value type carries an undischarged qualifier and `key` is free in
 *    scope, the implicit `key` (only on the outermost, un-nested map);
 *  - compiles the value-argument constraint block (assignments + predicates)
 *    with the binder(s) in scope, so `ProductName(Language = key)` and
 *    `ProductName(Language = lowerCase(key))` resolve;
 *  - stores the binder name and compiled constraints on the [MapType],
 *    recursing through nested maps (an inner value block can reference an outer
 *    binder).
 *
 * Structural validation of binder/constraint *positions* (binder only on a map
 * key, constraint only on a map value) happens globally in
 * [TokenProcessor.validateTypeArgumentBinderPositions]; this class assumes those
 * positions are legal and does the binding.
 */
class MapKeyBinderCompiler(
   private val tokenProcessor: TokenProcessor,
   private val fieldCompiler: FieldCompiler,
   private val errors: MutableList<CompilationError>
) {
   companion object {
      const val IMPLICIT_KEY_BINDER = "key"
   }

   /**
    * Returns [fieldType] with key binders and value constraints attached to any
    * [MapType] it contains. A no-op (returns the input) when the field type
    * contains no map.
    */
   fun bindMapKeys(
      fieldType: Type,
      typeReference: TypeReferenceContext,
      siblingFieldNames: Set<String>,
      argumentsInScope: List<Argument>
   ): Type {
      if (!containsMap(fieldType)) return fieldType
      // Every identifier referenced in any value-constraint block of this field
      // (used to warn on unused explicit binders - an outer binder may be used
      // only in a deeply-nested inner block).
      val referencedIdentifiers = identifiersInConstraints(typeReference)
      return rewrite(fieldType, typeReference, argumentsInScope, siblingFieldNames, referencedIdentifiers, nested = false)
   }

   private fun containsMap(type: Type): Boolean = when (type) {
      is ArrayType -> containsMap(type.memberType)
      is MapType -> true
      else -> false
   }

   private fun rewrite(
      type: Type,
      typeRef: TypeReferenceContext,
      enclosingBinders: List<Argument>,
      siblingFieldNames: Set<String>,
      referencedIdentifiers: Set<String>,
      nested: Boolean
   ): Type = when (type) {
      is ArrayType -> {
         val memberTypeRef = memberTypeReference(typeRef)
         val newMember = rewrite(type.memberType, memberTypeRef, enclosingBinders, siblingFieldNames, referencedIdentifiers, nested)
         if (newMember === type.memberType) type else type.copy(type = newMember)
      }

      is MapType -> processMap(type, typeRef, enclosingBinders, siblingFieldNames, referencedIdentifiers, nested)
      else -> type
   }

   /**
    * The typeReference describing an array's member, so the descent stays in step
    * with the type tree. An array of maps can be written two ways:
    *
    *  - Postfix `Map<lang: Language, ProductName>[]` - the `[]` marker rides on the
    *    map's own reference, so this same node already describes the member map
    *    (its two type arguments are the map's key and value).
    *  - Explicit generic `Array<Map<lang: Language, ProductName>>` - the array is
    *    its own reference with a single type argument, and the map's reference is
    *    that argument.
    *
    * We tell them apart by the argument count: a single type argument is the
    * explicit-generic wrapper (descend into it); anything else is the postfix form
    * (the current node already describes the member). Recurses naturally for
    * `Array<Array<Map<...>>>`.
    */
   private fun memberTypeReference(arrayTypeRef: TypeReferenceContext): TypeReferenceContext {
      val typeArgs = arrayTypeRef.typeArguments()?.typeArgument()
      return if (typeArgs != null && typeArgs.size == 1) typeArgs.single().typeReference() else arrayTypeRef
   }

   private fun processMap(
      mapType: MapType,
      typeRef: TypeReferenceContext,
      enclosingBinders: List<Argument>,
      siblingFieldNames: Set<String>,
      referencedIdentifiers: Set<String>,
      nested: Boolean
   ): MapType {
      val typeArgs = typeRef.typeArguments()?.typeArgument()
      // A bare `Map` (no type arguments, eg a retrofitted `foo : Map`) carries no
      // key or value to bind - leave it untouched.
      if (typeArgs == null) return mapType
      // The array descent (see memberTypeReference) always hands processMap the
      // map's own reference, and a well-formed map reference has exactly
      // [key, value]. Any other count is malformed source (eg `Map<A>` or
      // `Map<A, B, C>`), which is reported as a type error elsewhere - don't bind it.
      if (typeArgs.size != 2) return mapType
      val keyArg = typeArgs[0]
      val valueArg = typeArgs[1]

      val explicitBinderName = keyArg.identifier()?.text
      // Does the value carry an undischarged qualifier? (unwrap arrays)
      val valueIsQualified = ArrayType.memberTypeIfArray(mapType.valueType).effectiveQualifiers.isNotEmpty()

      val binderName: String? = when {
         explicitBinderName != null -> {
            when {
               explicitBinderName in siblingFieldNames -> errors.add(
                  CompilationError(
                     keyArg.identifier().start,
                     "Binder '$explicitBinderName' clashes with sibling field '$explicitBinderName'. Binder names must be unambiguous in the model body"
                  )
               )

               enclosingBinders.any { it.name == explicitBinderName } -> errors.add(
                  CompilationError(
                     keyArg.identifier().start,
                     "Binder '$explicitBinderName' clashes with an enclosing map binder named '$explicitBinderName'. Binder names must be unambiguous"
                  )
               )
            }
            explicitBinderName
         }

         // Implicit `key`: only on the outermost (un-nested) map whose value is a
         // qualified value, and only when `key` is free in scope (D1). On any
         // clash or nesting there is no implicit binder and no generated name.
         valueIsQualified && !nested
            && IMPLICIT_KEY_BINDER !in siblingFieldNames
            && enclosingBinders.none { it.name == IMPLICIT_KEY_BINDER } -> IMPLICIT_KEY_BINDER

         else -> null
      }

      val binderArgument = binderName?.let { ProjectionFunctionScope(it, mapType.keyType) }
      var scopesForValue = enclosingBinders + listOfNotNull(binderArgument)

      // Referencing `key` where it is not a declared binder is the sanctioned D1
      // diagnostic (rather than falling through to a generic 'unresolved
      // identifier'). Inject a synthetic binder so the value constraints still
      // compile, avoiding a confusing cascade of errors.
      val valueBlockIdentifiers = valueArg.parameterConstraint()?.let { identifiersIn(it) } ?: emptySet()
      if (IMPLICIT_KEY_BINDER in valueBlockIdentifiers && scopesForValue.none { it.name == IMPLICIT_KEY_BINDER }) {
         errors.add(
            CompilationError(
               valueArg.start,
               "`key` is unavailable here; declare a named binder (eg: Map<lang: ${mapType.keyType.toQualifiedName().typeName}, ...>)"
            )
         )
         scopesForValue = scopesForValue + ProjectionFunctionScope(IMPLICIT_KEY_BINDER, mapType.keyType)
      }

      // Recurse into the value type first, so a nested map's value block can see
      // this map's binder.
      val rewrittenValueType = rewrite(
         mapType.valueType, valueArg.typeReference(), scopesForValue, siblingFieldNames, referencedIdentifiers, nested = true
      )

      val valueConstraints = compileValueConstraints(valueArg.parameterConstraint(), mapType.valueType, scopesForValue)

      // A declared-but-unused explicit binder is a warning (symmetric with unused
      // model qualifiers, §2.2). The implicit `key` binder never warns.
      if (explicitBinderName != null && explicitBinderName !in referencedIdentifiers) {
         errors.add(
            CompilationError(
               keyArg.identifier().start,
               "Binder '$explicitBinderName' is declared but never used",
               severity = Severity.WARNING
            )
         )
      }

      return mapType.copy(
         keyBinderName = binderName,
         valueConstraints = valueConstraints,
         valueType = rewrittenValueType
      )
   }

   private fun compileValueConstraints(
      parameterConstraint: ParameterConstraintContext?,
      valueType: Type,
      scopes: List<Argument>
   ): List<Constraint> {
      if (parameterConstraint == null) return emptyList()
      val expressionCompiler = tokenProcessor.expressionCompiler(fieldCompiler, scopes)
      return ConstraintBuilder(expressionCompiler).build(parameterConstraint, valueType)
         .getOrElse {
            errors.addAll(it)
            emptyList()
         }
   }

   private fun identifiersInConstraints(node: ParserRuleContext): Set<String> {
      val out = mutableSetOf<String>()
      fun walk(n: ParseTree) {
         if (n is ParameterConstraintContext) out.addAll(identifiersIn(n))
         for (i in 0 until n.childCount) walk(n.getChild(i))
      }
      walk(node)
      return out
   }

   private fun identifiersIn(node: ParseTree): Set<String> {
      val out = mutableSetOf<String>()
      fun walk(n: ParseTree) {
         if (n is TaxiParser.IdentifierContext) out.add(n.text)
         for (i in 0 until n.childCount) walk(n.getChild(i))
      }
      walk(node)
      return out
   }
}
