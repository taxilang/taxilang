package lang.taxi.utils

fun String.quoted(quoteChar:String = "\""): String {
   return quoteChar + this + quoteChar
}
fun String.quotedIfNotAlready(quoteChar:String = "\"", quoteToReplace:String? = null): String {
   return when {
       this.startsWith(quoteChar) && this.endsWith(quoteChar) -> {
          this
       }
      quoteToReplace != null && this.startsWith(quoteToReplace) && this.endsWith(quoteToReplace) -> {
         this.removeSurrounding(quoteToReplace).quoted(quoteChar)
      }
       else -> {
          this.quoted(quoteChar)
       }
   }
}
fun Any.quotedIfNecessary(quoteChar:String = "\"", quoteToReplace:String? = null): String {
   return when(this) {
      is String -> this.quotedIfNotAlready(quoteChar, quoteToReplace)
      is Boolean -> this.toString()
      is Number -> this.toString()
      else -> this.toString()
   }
}

const val TRIPLE_QUOTE = "\"\"\""

/**
 * Writes this string as a Taxi string literal that reads back as exactly this string.
 *
 * Taxi strings don't process backslash escapes, and single- or double-quoted strings can't hold a line break or a
 * stray backslash, so the quotes are chosen from the content: double quotes, else single quotes, else triple quotes.
 */
fun String.asTaxiStringLiteral(): String {
   val needsTripleQuotes = this.contains('\n') || this.contains('\r') || this.contains('\\')
   return when {
      !needsTripleQuotes && !this.contains('"') -> this.quoted()
      !needsTripleQuotes && !this.contains('\'') -> this.quoted("'")
      !this.contains(TRIPLE_QUOTE) && !this.endsWith('"') -> this.quoted(TRIPLE_QUOTE)
      else -> error("Can't write this as a Taxi string literal: it needs triple quotes, but contains three double quotes in a row or ends with one: $this")
   }
}
