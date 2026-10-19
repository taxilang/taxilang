package lang.taxi.generators.openApi.v3

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES
import com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.swagger.v3.oas.models.media.Schema
import lang.taxi.generators.Logger
import lang.taxi.generators.SchemaMetadataAnnotations
import lang.taxi.generators.openApi.v3.TaxiExtension.Companion.extensionKey
import lang.taxi.types.Annotation

data class TaxiExtension(
   val name: String,
   val create: Boolean?,

   @field:JsonInclude(JsonInclude.Include.NON_EMPTY)
   val inherits: List<String> = emptyList()
) {
   companion object {
      const val extensionKey = "x-taxi-type"

      const val createModelByDefault = true
      const val createTypeByDefault = false
   }

   fun shouldGenerateFor(schema: Schema<*>): Boolean = when {
      schema.isModel() && (create ?: createModelByDefault) -> true
      schema.isType() && (create ?: createTypeByDefault) -> true
      else -> false
   }
}

private val objectMapper = jacksonObjectMapper()
   .configure(FAIL_ON_UNKNOWN_PROPERTIES, false)
   .configure(ALLOW_COERCION_OF_SCALARS, false)

val Schema<*>.taxiExtension: TaxiExtension?
   get() = extensions?.get(extensionKey)?.let { extensionObject ->
      objectMapper.convertValue(extensionObject, TaxiExtension::class.java)
   }

/**
 * `x-taxi-annotations`: annotations for the member generated from a spec object, as a list
 * of strings in Taxi annotation syntax - `x-taxi-annotations: ["@Id", "@Cache(ttl = 30)"]`.
 * On a property they annotate the field; on a component schema, the type or model; on an
 * operation, parameter or request body, the operation or its parameter.
 *
 * Kept apart from `x-taxi-type`, since a member's annotations don't depend on its type: a
 * field can be `@Id` whether or not the spec names its taxi type.
 */
object TaxiAnnotationsExtension {
   const val extensionKey = "x-taxi-annotations"
}

/**
 * The annotations declared with `x-taxi-annotations` on this schema. Declarations that can't
 * be read are reported to [logger], naming [declaredOn], and left out.
 */
fun Schema<*>.taxiAnnotations(declaredOn: String, logger: Logger): List<Annotation> =
   taxiAnnotations(extensions, declaredOn, logger)

/**
 * The annotations declared with `x-taxi-annotations` in [extensions] - the extensions of any
 * spec object (an operation, a parameter, a request body). Declarations that can't be read
 * are reported to [logger], naming [declaredOn], and left out.
 */
fun taxiAnnotations(extensions: Map<String, Any?>?, declaredOn: String, logger: Logger): List<Annotation> =
   SchemaMetadataAnnotations.read(extensions?.get(TaxiAnnotationsExtension.extensionKey), declaredOn, logger)
