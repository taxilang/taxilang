package lang.taxi.compiler

object StringVariables {
   /**
    * Strips the ${" "} or the ${' '} from a variable name
    */
   private fun String.removeVariableWrapper():String = this.substring(3, this.length - 2)
   fun getVariableName(key: Any): String? {
      return when {
         key is String -> getVariableName(key)
         else -> null
      }
   }
   fun getVariableName(key: String): String? {
      return when {
         key.startsWith("\${\"") && key.endsWith("\"}") -> { key.removeVariableWrapper() }
         key.startsWith("\${\'") && key.endsWith("\'}") -> { key.removeVariableWrapper() }
         else -> null
      }
   }

}

