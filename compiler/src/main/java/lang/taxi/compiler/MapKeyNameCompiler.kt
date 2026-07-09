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
 * Attaches key names and value constraints to the [MapType]s in a field's type,
 * for qualified values.
 *
 * A map key can be given a name so the map's value can refer to it. In
 * `Map<lang: Language, ProductName(Language = lang)>` the key is named `lang`, and
 * the value uses it to supply its Language qualifier.
 *
 * If the map's value is a qualified value and nothing else in scope is called
 * `key`, the key is available under the name `key` automatically (only on the
 * outermost, un-nested map). Nested maps and name clashes get no automatic name -
 * give the key an explicit name.
 *
 * Given a Map-typed field, this:
 *  - works out the key's name - explicit (`Map<lang: Language, ...>`) or the
 *    automatic `key`;
 *  - compiles the value's constraint block (assignments + predicates) with the key
 *    name(s) in scope, so `ProductName(Language = key)` and
 *    `ProductName(Language = lowerCase(key))` resolve;
 *  - stores the key name and compiled constraints on the [MapType], recursing
 *    through nested maps (an inner value block can refer to an outer key name).
 *
 * Checking that key names and constraints appear in legal positions (a name only
 * on a map key, a constraint only on a map value) happens in
 * [TokenProcessor.validateKeyNamePositions]; this class assumes those positions
 * are legal and does the binding.
 */
class MapKeyNameCompiler(
   private val tokenProcessor: TokenProcessor,
   private val fieldCompiler: FieldCompiler,
   private val errors: MutableList<CompilationError>
) {
   companion object {
      const val IMPLICIT_KEY_NAME = "key"
   }

   /**
    * Returns [fieldType] with key names and value constraints attached to any
    * [MapType] it contains. A no-op (returns the input) when the field type
    * contains no map.
    */
   fun compileKeyNames(
      fieldType: Type,
      typeReference: TypeReferenceContext,
      siblingFieldNames: Set<String>,
      argumentsInScope: List<Argument>
   ): Type {
      if (!containsMap(fieldType)) return fieldType
      // Every identifier referenced in any value-constraint block of this field
      // (used to warn on unused explicit key names - an outer key name may be used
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
      enclosingKeyNames: List<Argument>,
      siblingFieldNames: Set<String>,
      referencedIdentifiers: Set<String>,
      nested: Boolean
   ): Type = when (type) {
      is ArrayType -> {
         val memberTypeRef = memberTypeReference(typeRef)
         val newMember = rewrite(type.memberType, memberTypeRef, enclosingKeyNames, siblingFieldNames, referencedIdentifiers, nested)
         if (newMember === type.memberType) type else type.copy(type = newMember)
      }

      is MapType -> processMap(type, typeRef, enclosingKeyNames, siblingFieldNames, referencedIdentifiers, nested)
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
      enclosingKeyNames: List<Argument>,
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

      val explicitKeyName = keyArg.identifier()?.text
      // Does the value have an unresolved qualifier? (unwrap arrays)
      val valueIsQualified = ArrayType.memberTypeIfArray(mapType.valueType).effectiveQualifiers.isNotEmpty()

      val resolvedKeyName: String? = when {
         explicitKeyName != null -> {
            when {
               explicitKeyName in siblingFieldNames -> errors.add(
                  CompilationError(
                     keyArg.identifier().start,
                     "The key name '$explicitKeyName' clashes with a field of the same name in this model. Choose a different key name."
                  )
               )

               enclosingKeyNames.any { it.name == explicitKeyName } -> errors.add(
                  CompilationError(
                     keyArg.identifier().start,
                     "The key name '$explicitKeyName' clashes with an enclosing map key of the same name. Choose a different key name."
                  )
               )
            }
            explicitKeyName
         }

         // Automatic `key`: only on the outermost (un-nested) map whose value is a
         // qualified value, and only when nothing else in scope is called `key`. On
         // any clash or nesting there is no automatic name.
         valueIsQualified && !nested
            && IMPLICIT_KEY_NAME !in siblingFieldNames
            && enclosingKeyNames.none { it.name == IMPLICIT_KEY_NAME } -> IMPLICIT_KEY_NAME

         else -> null
      }

      val keyArgument = resolvedKeyName?.let { ProjectionFunctionScope(it, mapType.keyType) }
      var scopesForValue = enclosingKeyNames + listOfNotNull(keyArgument)

      // Referencing `key` where it is not a declared key name gets a clear message
      // (rather than falling through to a generic 'unresolved identifier'). Inject a
      // synthetic key name so the value constraints still compile, avoiding a
      // confusing cascade of errors.
      val valueBlockIdentifiers = valueArg.parameterConstraint()?.let { identifiersIn(it) } ?: emptySet()
      if (IMPLICIT_KEY_NAME in valueBlockIdentifiers && scopesForValue.none { it.name == IMPLICIT_KEY_NAME }) {
         errors.add(
            CompilationError(
               valueArg.start,
               "`key` is unavailable here; give the key a name (eg: Map<lang: ${mapType.keyType.toQualifiedName().typeName}, ...>) and refer to it by that name."
            )
         )
         scopesForValue = scopesForValue + ProjectionFunctionScope(IMPLICIT_KEY_NAME, mapType.keyType)
      }

      // Recurse into the value type first, so a nested map's value block can see
      // this map's key name.
      val rewrittenValueType = rewrite(
         mapType.valueType, valueArg.typeReference(), scopesForValue, siblingFieldNames, referencedIdentifiers, nested = true
      )

      val valueConstraints = compileValueConstraints(valueArg.parameterConstraint(), mapType.valueType, scopesForValue)

      // A declared-but-unused explicit key name is a warning (like an unused model
      // qualifier). The automatic `key` never warns.
      if (explicitKeyName != null && explicitKeyName !in referencedIdentifiers) {
         errors.add(
            CompilationError(
               keyArg.identifier().start,
               "The key name '$explicitKeyName' is declared but never used",
               severity = Severity.WARNING
            )
         )
      }

      return mapType.copy(
         keyName = resolvedKeyName,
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
