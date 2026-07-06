package lang.taxi.types

object Collections {
   /**
    * If the provided type is an array or a stream, returns the inner member type.
    */
   fun memberTypeOrType(type: Type):Type {
      return when (type) {
         is ArrayType -> type.memberType
         is StreamType -> type.type
         else -> type
      }
   }

   /**
    * Indicates if the provided type is a collection (an array or a stream).
    * Collection options (limit, orderBy, etc.) are only valid against collection types.
    */
   fun isCollection(type: Type): Boolean {
      return type is ArrayType || type is StreamType
   }
}
