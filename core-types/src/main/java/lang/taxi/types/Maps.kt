package lang.taxi.types

object Maps {
   fun mapOf(keyType: Type, valueType: Type): MapType{
      return MapType(keyType, valueType, CompilationUnit.unspecified())
   }
}
