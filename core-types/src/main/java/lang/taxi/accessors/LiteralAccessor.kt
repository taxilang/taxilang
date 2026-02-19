package lang.taxi.accessors

import lang.taxi.types.PrimitiveType
import lang.taxi.types.TaxiStatementGenerator
import lang.taxi.types.Type
import lang.taxi.utils.quoted
import java.math.BigDecimal
import java.time.temporal.Temporal

object NullValue {
   // This is the value that's output when this is .toString()'ed in a
   // taxi expression that contains a null, which has .asTaxi() called on it
   override fun toString(): String = "null"
}

data class LiteralAccessor(val value: Any, override val returnType:Type = returnTypeOf(value)) : Accessor, TaxiStatementGenerator {
   companion object {
      fun isNullLiteral(accessor: LiteralAccessor) = accessor.value == NullValue
      fun typedNull(type:Type) = LiteralAccessor(NullValue, returnType = type)

      // value is intentionally not nullable, as it's expected that NullValue will be passed
      // rather than an actual null
      // nullType is nullable because in some scenarios, it's not guaranteed (eg., it isn't know yet).
      // if nullType is passed as null, any is used
      fun valueOrTypedNull(value: Any, nullType: Type?): LiteralAccessor {
         return if (value == NullValue) {
            val nullTypeOrAny = nullType ?: PrimitiveType.ANY
            typedNull(nullTypeOrAny)
         } else {
            LiteralAccessor(value)
         }
      }
      fun returnTypeOf(value:Any): PrimitiveType {
         return when (value) {
            is String -> PrimitiveType.STRING
            is Int -> PrimitiveType.INTEGER
            is Double -> PrimitiveType.DECIMAL
            is BigDecimal -> PrimitiveType.DECIMAL
            is Boolean -> PrimitiveType.BOOLEAN
            else -> {
               PrimitiveType.ANY
            }
         }
      }
   }

   override fun asTaxi(): String {
      return when (value) {
         is String -> value.quoted()
         is Temporal -> value.toString().quoted()
         else -> value.toString()
      }
   }

}
