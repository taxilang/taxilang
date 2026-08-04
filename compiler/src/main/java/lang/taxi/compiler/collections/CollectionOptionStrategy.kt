package lang.taxi.compiler.collections

import arrow.core.Either
import lang.taxi.CompilationError
import lang.taxi.TaxiParser
import lang.taxi.compiler.ExpressionCompiler
import lang.taxi.expressions.Expression
import lang.taxi.toCompilationUnit
import lang.taxi.types.CollectionOptions
import lang.taxi.types.Type
import org.antlr.v4.runtime.ParserRuleContext

/**
 * A function that folds a single compiled option into the accumulating [CollectionOptions].
 * Each strategy produces one of these on success, keeping [CollectionOptions] immutable.
 */
typealias CollectionOptionsMutation = (CollectionOptions) -> CollectionOptions

/**
 * Strategy for compiling and validating a single named collection option
 * (eg `limit`, `orderBy`).
 *
 * Each option is self-contained: it knows its keyword, how to interpret its value,
 * and which rules it must satisfy.  Cross-option rules (eg `after`/`before` being
 * mutually exclusive) are enforced by [CollectionOptionsCompiler], not here.
 */
interface CollectionOptionStrategy {
   /** The taxi keyword that selects this option (eg `limit`). */
   val optionName: String

   /**
    * A one or two sentence, human-readable description of what this option does,
    * suitable for showing in an editor tooltip (eg on completion / hover).
    */
   val description: String

   /**
    * A short description of the value this option expects
    * (eg `"Int expression"`, `"orderBy term or list: Type asc|desc"`),
    * suitable for showing alongside the option name in tooling.
    */
   val valueDescription: String

   /**
    * Compiles and validates this option's value.
    * Returns a [CollectionOptionsMutation] to apply on success, or the compilation errors.
    */
   fun compile(option: CollectionOptionCompilation): Either<List<CompilationError>, CollectionOptionsMutation>
}

/**
 * The single parsed value of an option, normalised into an ordered list of terms.
 *
 * Every option shares one value grammar ([TaxiParser.CollectionOptionValueContext]):
 *  - `limit: 10`                       -> one term, no direction
 *  - `orderBy: DateOfBirth desc`       -> one term with a direction
 *  - `orderBy: [a desc, b asc]`        -> a list of terms
 *  - `uniqueBy: [CountryCode, NiNo]`   -> a list of terms, no directions
 *
 * Strategies interpret the terms according to their own rules.
 */
class CollectionOptionCompilation(
   private val optionContext: TaxiParser.CollectionOptionContext,
   /** The (already validated as a collection) type the options are being applied to. */
   val collectionType: Type,
   private val expressionCompiler: ExpressionCompiler
) {
   val optionName: String = optionContext.identifier().text

   private val value: TaxiParser.CollectionOptionValueContext = optionContext.collectionOptionValue()

   /** True when the value was written as a bracketed list (`[...]`). */
   val isList: Boolean = value.orderByList() != null

   val terms: List<RawOrderTerm> = if (isList) {
      value.orderByList().orderBySpec().map { RawOrderTerm(it) }
   } else {
      listOf(RawOrderTerm(value.orderBySpec()))
   }

   fun compileExpression(term: RawOrderTerm): Either<List<CompilationError>, Expression> =
      expressionCompiler.compile(term.expressionContext)

   /** Builds an error anchored at the option (or a more specific child context). */
   fun error(message: String, context: ParserRuleContext = optionContext): List<CompilationError> =
      listOf(CompilationError(context.toCompilationUnit(), message))
}

/**
 * A single ordering term as it appears in source, before compilation:
 * an expression with an optional trailing sort direction (`asc` / `desc`).
 */
class RawOrderTerm(private val spec: TaxiParser.OrderBySpecContext) {
   val expressionContext: TaxiParser.ExpressionGroupContext = spec.expressionGroup()
   val directionContext: TaxiParser.CollectionSortDirectionContext? = spec.collectionSortDirection()
   val directionToken: String? = directionContext?.identifier()?.text
}
