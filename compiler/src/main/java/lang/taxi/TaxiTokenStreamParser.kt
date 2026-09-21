package lang.taxi

import org.antlr.v4.runtime.BailErrorStrategy
import org.antlr.v4.runtime.CharStream
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.ConsoleErrorListener
import org.antlr.v4.runtime.TokenStream
import org.antlr.v4.runtime.atn.PredictionMode
import org.antlr.v4.runtime.misc.ParseCancellationException

interface TaxiTokenStreamParser {

   fun parse(input: CharStream): TokenStreamParseResult
}


open class DefaultTaxiTokenStreamParser : TaxiTokenStreamParser {
   override fun parse(input: CharStream): TokenStreamParseResult {
      val lexer = TaxiLexer(input)
      // We ignore lexer errors, and let the parser handle syntax problems.
      // Without this, there's just a bunch of noise in the console.
      lexer.removeErrorListeners()

      val commonTokenStream = CommonTokenStream(lexer)
      return parse(commonTokenStream, input.sourceName)
   }

   protected open fun buildParser(tokenStream: TokenStream): TaxiParser {
      return TaxiParser(tokenStream)
   }

   /**
    * Parses the token stream in two stages.
    *
    * Stage one parses using SLL prediction, which decides which grammar rule applies
    * by looking at the upcoming tokens only.  It's much faster than full LL prediction,
    * which walks the whole stack of rules the parser is currently inside, and can't be cached.
    * SLL either produces exactly the same result as full LL, or it gives up - it never
    * produces a different parse tree.  When it gives up we throw the result away and start again.
    *
    * Stage two is the original parse, using full LL prediction and the normal error handling.
    * It runs when stage one gave up, which happens when the source has a syntax error, and
    * occasionally on valid-but-tricky source.  Everything a caller sees for broken source -
    * the error messages, the recovery, the tokens that were collected - comes from this stage,
    * so it behaves exactly as it did before stage one existed.
    */
   fun parse(tokenStream: TokenStream, sourceName: String): TokenStreamParseResult {
      return parseWithSllPrediction(tokenStream)
         ?: parseWithFullLlPrediction(tokenStream, sourceName)
   }

   /**
    * The fast path.  Returns null if SLL prediction couldn't parse the source,
    * in which case the caller should fall back to [parseWithFullLlPrediction].
    */
   private fun parseWithSllPrediction(tokenStream: TokenStream): TokenStreamParseResult? {
      val parser = buildParser(tokenStream)
      parser.interpreter.predictionMode = PredictionMode.SLL
      // Bail out at the first sign of trouble, rather than trying to recover.
      // Recovery is the slow path's job.
      parser.errorHandler = BailErrorStrategy()
      parser.removeErrorListeners()

      val listener = TokenCollator()
      parser.addParseListener(listener)

      return try {
         parser.document()
         // BailErrorStrategy means we only get here if there were no syntax errors at all.
         TokenStreamParseResult(listener.tokens(), emptyList())
      } catch (e: ParseCancellationException) {
         null
      } catch (e: Exception) {
         // Something else went wrong (most likely a bug in the compiler).
         // Let the slow path run, so it reports the problem the way it always has.
         null
      }
   }

   private fun parseWithFullLlPrediction(tokenStream: TokenStream, sourceName: String): TokenStreamParseResult {
      tokenStream.seek(0)
      // Build a fresh parser, rather than reusing the one from the fast path.
      // Subclasses use buildParser() to install their own error handling, which the fast path replaces.
      val parser = buildParser(tokenStream)
      parser.interpreter.predictionMode = PredictionMode.LL
      parser.removeErrorListeners()

      val listener = TokenCollator()
      val errorListener = CollectingErrorListener(sourceName, listener)
      parser.addParseListener(listener)
      parser.addErrorListener(errorListener)
      // Use CompilerExceptions for runtime exceptions thrown by the compiler
      // (rather than problems in the source code being compiled)
      // These exceptions represent bugs in the compiler
      val compilerExceptions = mutableListOf<CompilationError>()

      try {
         // Calling document triggers the parsing
         parser.document()
      } catch (e: Exception) {
         compilerExceptions.add(
            CompilationError(
               parser.currentToken,
               "An exception occurred in the compilation process.  This is likely a bug in the Taxi Compiler. \n ${e.message}",
               parser.currentToken?.tokenSource?.sourceName
                  ?: "Unknown"
            )
         )
      }

      val result = TokenStreamParseResult(listener.tokens(), compilerExceptions + errorListener.errors)
      return result
   }

}
