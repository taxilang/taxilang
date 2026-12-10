package lang.taxi.generators.openApi.v3

import io.swagger.v3.oas.models.media.Schema
import lang.taxi.generators.Logger

/**
 * `x-taxi-satisfies`: what the member generated from a spec object satisfies, written as the
 * names that follow `satisfies` in Taxi. The value is a name, or a list of names.
 *
 * - On a component schema, the concepts and relationships the model satisfies:
 *   `x-taxi-satisfies: [fibo.CorporateBond, fibo.isIssuedBy]` generates
 *   `model Bond satisfies fibo.CorporateBond, fibo.isIssuedBy`.
 * - On a property, what the field is bound to: a relationship (`fibo.isIssuedBy`), or a member
 *   of a concept (`fibo.Person::EmailAddress`). `x-taxi-satisfies: fibo.isIssuedBy` generates
 *   `issuer: IssuerReference satisfies fibo.isIssuedBy`.
 * - On an operation, the intents it satisfies: `x-taxi-satisfies: SubmitBondOrder` generates
 *   `write operation submitOrder(...): OrderAcknowledgement satisfies SubmitBondOrder`.
 *
 * A name without a namespace is put in the spec's namespace, as for `x-taxi-type`.
 * Names aren't checked here: the compiler reports a name that doesn't exist, or that names the
 * wrong kind of thing, when the generated Taxi is compiled.
 *
 * Kept apart from `x-taxi-type`, for the same reason as `x-taxi-annotations`: what a member
 * satisfies doesn't depend on whether the spec names its taxi type.
 */
object TaxiSatisfiesExtension {
   const val extensionKey = "x-taxi-satisfies"
}

/** Whether this schema has an `x-taxi-satisfies`, whatever its value */
val Schema<*>.declaresTaxiSatisfies: Boolean
   get() = extensions?.containsKey(TaxiSatisfiesExtension.extensionKey) == true

/**
 * The names declared with `x-taxi-satisfies` on this schema. Values that can't be read are
 * reported to [logger], naming [declaredOn], and left out.
 */
fun Schema<*>.taxiSatisfies(declaredOn: String, logger: Logger): List<String> =
   taxiSatisfies(extensions, declaredOn, logger)

/**
 * The names declared with `x-taxi-satisfies` in [extensions] - the extensions of any spec
 * object, such as an operation. The value can be a single name (`fibo.isIssuedBy`) or a list
 * of names. Anything else - a number, an object, a blank name - is reported to [logger] as a
 * warning naming [declaredOn], and left out.
 */
fun taxiSatisfies(extensions: Map<String, Any?>?, declaredOn: String, logger: Logger): List<String> {
   val key = TaxiSatisfiesExtension.extensionKey
   val declared = when (val value = extensions?.get(key)) {
      null -> return emptyList()
      is String -> listOf(value)
      is Collection<*> -> value
      else -> {
         logger.warn("The $key on $declaredOn should be a name, or a list of names such as [fibo.CorporateBond], but was $value. It has been ignored")
         return emptyList()
      }
   }
   return declared.mapNotNull { name ->
      if (name is String && name.isNotBlank()) {
         name.trim()
      } else {
         logger.warn("The $key entry '$name' on $declaredOn isn't a name, such as fibo.CorporateBond, so it has been ignored")
         null
      }
   }
}
