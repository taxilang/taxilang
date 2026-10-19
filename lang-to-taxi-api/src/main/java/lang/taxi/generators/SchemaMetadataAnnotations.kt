package lang.taxi.generators

import lang.taxi.TaxiLexer
import lang.taxi.TaxiParser
import lang.taxi.isNullValue
import lang.taxi.types.Annotation
import lang.taxi.value
import org.antlr.v4.runtime.BailErrorStrategy
import org.antlr.v4.runtime.BaseErrorListener
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.RecognitionException
import org.antlr.v4.runtime.Recognizer
import org.antlr.v4.runtime.Token
import org.antlr.v4.runtime.misc.ParseCancellationException

/**
 * Reads the annotations a source declares for a member in its own metadata, written in Taxi's
 * annotation syntax - for example OpenAPI's `x-taxi-annotations: ["@Id", "@Cache(ttl = 30)"]`.
 * The counterpart of [SchemaMetadataTaxiDefinition], which reads the member's type.
 *
 * Each declaration is a string holding one or more annotations (`"@Id"`, or
 * `"@Id @Cache(ttl = 30)"`), so formats that carry a list and formats that carry a single
 * string can both use it.
 *
 * Annotations are read as written: a name and its parameters. Names aren't resolved against
 * any annotation types here - that happens when the generated Taxi is compiled, as for any
 * other annotation. Parameter values can be strings, numbers and booleans.
 *
 * A declaration that can't be read doesn't stop generation: it's reported as a warning and
 * left out, and the rest are still used.
 */
object SchemaMetadataAnnotations {

   /** The outcome of reading one declaration: its annotations, or why it couldn't be read */
   sealed interface ParseResult {
      /**
       * [annotations] as read, and [written]: the text of each one as it appears in the
       * declaration, in the same order - so a writer can take one annotation out of a
       * declaration that holds several and keep the rest as written.
       */
      data class Parsed(val annotations: List<Annotation>, val written: List<String> = emptyList()) : ParseResult
      data class Invalid(val reason: String) : ParseResult
   }

   /**
    * Reads [declarations], as found in the source's metadata: a list of strings, or a single
    * string. Null means nothing was declared. Anything that can't be read - a declaration that
    * isn't valid annotation syntax, or a value of the wrong shape - is reported to [logger]
    * as a warning naming [declaredOn] (where the declaration was found, worded for the user),
    * and left out.
    */
   fun read(declarations: Any?, declaredOn: String, logger: Logger): List<Annotation> {
      val sources = when (declarations) {
         null -> return emptyList()
         is String -> listOf(declarations)
         is Collection<*> -> declarations
         else -> {
            logger.warn("The taxi annotations declared on $declaredOn should be a list of strings, such as [\"@Id\"], but was ${declarations}. They have been ignored")
            return emptyList()
         }
      }
      return sources.flatMap { source ->
         if (source !is String) {
            logger.warn("The taxi annotation $source declared on $declaredOn isn't a string, such as \"@Id\", so it has been ignored")
            return@flatMap emptyList()
         }
         when (val result = parse(source)) {
            is ParseResult.Parsed -> result.annotations
            is ParseResult.Invalid -> {
               logger.warn("The taxi annotation '$source' declared on $declaredOn has been ignored: ${result.reason}")
               emptyList()
            }
         }
      }
   }

   /**
    * Reads one declaration, which may hold several annotations separated by whitespace.
    * A blank declaration holds no annotations.
    */
   fun parse(source: String): ParseResult {
      val lexer = TaxiLexer(CharStreams.fromString(source))
      lexer.removeErrorListeners()
      lexer.addErrorListener(ThrowingErrorListener)
      val tokens = CommonTokenStream(lexer)
      val parser = TaxiParser(tokens)
      parser.removeErrorListeners()
      // Stop at the first problem rather than recovering, so a bad declaration is left out
      // whole instead of being read as something it doesn't say.
      parser.errorHandler = BailErrorStrategy()

      val contexts = try {
         buildList<TaxiParser.AnnotationContext> {
            while (tokens.LA(1) != Token.EOF) {
               add(parser.annotation())
            }
         }
      } catch (e: ParseCancellationException) {
         return ParseResult.Invalid(describeSyntaxError(e))
      }

      val annotations = contexts.map { context ->
         when (val parameters = parameters(context)) {
            is Parameters.Read -> Annotation(context.qualifiedName().text, parameters.values)
            is Parameters.Unsupported -> return ParseResult.Invalid(parameters.reason)
         }
      }
      val written = contexts.map { context -> source.substring(context.start.startIndex, context.stop.stopIndex + 1) }
      return ParseResult.Parsed(annotations, written)
   }

   /**
    * Whether two annotation names, as written, name the same annotation: when they're equal,
    * or when one is written without a namespace and matches the last part of the other
    * (`Id` and `com.acme.Id`). Two names with different namespaces never match.
    */
   fun sameName(a: String, b: String): Boolean = when {
      a == b -> true
      !a.contains('.') -> b.substringAfterLast('.') == a
      !b.contains('.') -> a.substringAfterLast('.') == b
      else -> false
   }

   /**
    * [declared] added to the annotations a generator produced itself ([generated]). Where both
    * have an annotation of the same name, the declared one is kept: the source's own metadata
    * says what the user asked for.
    */
   fun merge(generated: Collection<Annotation>, declared: Collection<Annotation>): List<Annotation> {
      if (declared.isEmpty()) return generated.toList()
      val declaredNames = declared.map { it.name }.toSet()
      return generated.filterNot { it.name in declaredNames } + declared
   }

   /**
    * [declared] without the annotations that would replace one of [kept]: annotations the
    * generator has to keep as it made them, because they say how the member is used - an
    * operation's URL and method, the name a parameter is sent as. A declared annotation
    * replaces a kept one when it has the same name ([sameName]): in full
    * (`taxi.http.HttpOperation`) or without its namespace (`HttpOperation`). Each one left out is reported to [logger]
    * as a warning naming [declaredOn].
    *
    * Use before [merge], so that the kept annotations survive it.
    */
   fun withoutReplacementsOf(
      kept: Collection<Annotation>,
      declared: Collection<Annotation>,
      declaredOn: String,
      logger: Logger
   ): List<Annotation> = declared.filter { annotation ->
      val replaced = kept.firstOrNull { sameName(it.name, annotation.name) }
      if (replaced != null) {
         logger.warn(
            "The taxi annotation @${annotation.name} declared on $declaredOn has been ignored: the generator writes @${replaced.name} there itself, " +
               "from the spec, and it can't be replaced"
         )
      }
      replaced == null
   }

   private sealed interface Parameters {
      data class Read(val values: Map<String, Any>) : Parameters
      data class Unsupported(val reason: String) : Parameters
   }

   /**
    * The annotation's parameters, by name. A single unnamed value is called `value`, as the
    * compiler does.
    */
   private fun parameters(annotation: TaxiParser.AnnotationContext): Parameters {
      val pairs: List<Pair<String, TaxiParser.ElementValueContext>> = when {
         annotation.elementValue() != null -> listOf("value" to annotation.elementValue())
         annotation.elementValuePairs() != null -> annotation.elementValuePairs().elementValuePair()
            .filterNotNull()
            .map { it.identifier().text to it.elementValue() }

         else -> emptyList()
      }
      val values = pairs.associate { (name, elementValue) ->
         val value = literalValue(elementValue)
            ?: return Parameters.Unsupported(
               "the value of '$name' in @${annotation.qualifiedName().text} is ${elementValue.text}, but only strings, numbers and booleans are supported"
            )
         name to value
      }
      return Parameters.Read(values)
   }

   /**
    * The value of a string, number or boolean; null for anything else. Strings containing a
    * double quote are left out too, as the generated Taxi couldn't write them back.
    */
   private fun literalValue(elementValue: TaxiParser.ElementValueContext): Any? {
      val literal = elementValue.literal() ?: return null
      if (literal.isNullValue()) return null
      val value = literal.value()
      return if (value is String && value.contains('"')) null else value
   }

   private fun describeSyntaxError(e: ParseCancellationException): String {
      val token = (e.cause as? RecognitionException)?.offendingToken
      return when {
         token == null -> e.message ?: "it isn't valid annotation syntax"
         token.type == Token.EOF -> "it ends before the annotation is complete. Annotations are written as @Name or @Name(param = value)"
         else -> "unexpected '${token.text}' at position ${token.charPositionInLine + 1}. Annotations are written as @Name or @Name(param = value)"
      }
   }

   /** Turns a lexer error (a character Taxi doesn't use) into the same failure as a parser error */
   private object ThrowingErrorListener : BaseErrorListener() {
      override fun syntaxError(
         recognizer: Recognizer<*, *>?,
         offendingSymbol: Any?,
         line: Int,
         charPositionInLine: Int,
         msg: String?,
         e: RecognitionException?
      ) {
         throw ParseCancellationException("unexpected character at position ${charPositionInLine + 1}. Annotations are written as @Name or @Name(param = value)")
      }
   }
}
