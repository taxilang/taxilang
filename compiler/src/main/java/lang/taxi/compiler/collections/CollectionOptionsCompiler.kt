package lang.taxi.compiler.collections

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.CompilationError
import lang.taxi.TaxiParser
import lang.taxi.messages.Severity
import lang.taxi.compiler.ExpressionCompiler
import lang.taxi.toCompilationUnit
import lang.taxi.types.CollectionOptions
import lang.taxi.types.Collections
import lang.taxi.types.SortDirection
import lang.taxi.types.Type

/**
 * Compiles the named collection options declared inside a [TaxiParser.ParameterConstraintContext]
 * (eg the `limit: 10, orderBy: DateOfBirth desc` in `Person[](Age > 18, limit: 10, orderBy: DateOfBirth desc)`).
 *
 * Responsibilities:
 *  - reject options applied to non-collection types;
 *  - reject unknown option names and duplicates;
 *  - delegate compilation & per-option validation to a [CollectionOptionStrategy];
 *  - enforce cross-option rules (mutual exclusivity) and emit advisory warnings.
 *
 * The predicate part of the constraint (if any) is handled separately by the
 * existing constraint compilation; this class only deals with named options.
 */
class CollectionOptionsCompiler(
   private val expressionCompiler: ExpressionCompiler
) {
   companion object {
      private val strategies: List<CollectionOptionStrategy> = listOf(
         LimitOptionStrategy(),
         OffsetOptionStrategy(),
         AfterOptionStrategy(),
         BeforeOptionStrategy(),
         OrderByOptionStrategy(),
         UniqueByOptionStrategy()
      )
      private val strategiesByName: Map<String, CollectionOptionStrategy> = strategies.associateBy { it.optionName }
      val validOptionNames: List<String> = strategies.map { it.optionName }

      /**
       * The set of sort directions accepted by ordering options (`orderBy`).
       * Sourced from [SortDirection] so tooling stays in step with the language.
       */
      val sortDirections: List<String> = SortDirection.values().map { it.symbol }

      /**
       * The vocabulary of collection options that the compiler recognises, as a tooling-facing
       * description.  Built from the [strategies] list, so a newly-registered strategy automatically
       * appears here (and, being derived from the same source, can never drift from [validOptionNames]).
       *
       * Intended for consumers such as the language server, which need option names, the value each
       * expects, and human-readable docs for completion / hover without re-hardcoding a list the
       * compiler already owns.
       */
      fun vocabulary(): List<CollectionOptionSpec> = strategies.map { strategy ->
         CollectionOptionSpec(
            name = strategy.optionName,
            description = strategy.description,
            valueDescription = strategy.valueDescription
         )
      }
   }

   fun compile(
      parameterConstraint: TaxiParser.ParameterConstraintContext?,
      collectionType: Type
   ): Either<List<CompilationError>, CollectionOptions> {
      val optionList = parameterConstraint?.collectionOptionList()
         ?: return CollectionOptions.EMPTY.right()
      val optionContexts = optionList.collectionOption()
      if (optionContexts.isEmpty()) {
         return CollectionOptions.EMPTY.right()
      }

      // Options are a collection-level concern - reject them on scalar/non-collection types.
      if (!Collections.isCollection(collectionType)) {
         val optionNames = optionContexts.map { it.identifier().text }.distinct().joinToString(", ")
         return listOf(
            CompilationError(
               optionList.toCompilationUnit(),
               "Collection options ($optionNames) can only be applied to collection types, " +
                  "but ${collectionType.toQualifiedName().shortDisplayName} is not a collection."
            )
         ).left()
      }

      val errors = mutableListOf<CompilationError>()
      val mutations = mutableListOf<CollectionOptionsMutation>()
      val seenOptions = mutableSetOf<String>()

      optionContexts.forEach { optionContext ->
         val name = optionContext.identifier().text
         val strategy = strategiesByName[name]
         when {
            strategy == null -> errors += CompilationError(
               optionContext.toCompilationUnit(),
               "Unknown collection option '$name'. Valid options are: ${validOptionNames.joinToString(", ")}."
            )

            !seenOptions.add(name) -> errors += CompilationError(
               optionContext.toCompilationUnit(),
               "Collection option '$name' is specified more than once."
            )

            else -> strategy.compile(CollectionOptionCompilation(optionContext, collectionType, expressionCompiler))
               .fold(
                  { optionErrors -> errors += optionErrors },
                  { mutation -> mutations += mutation }
               )
         }
      }

      if (errors.isNotEmpty()) {
         return errors.left()
      }

      val options = mutations.fold(CollectionOptions.EMPTY) { accumulated, mutation -> mutation(accumulated) }

      val crossOptionErrors = crossOptionErrors(options, optionList)
      if (crossOptionErrors.isNotEmpty()) {
         return crossOptionErrors.left()
      }

      // Non-fatal advisory warnings are surfaced through the shared message stream.
      expressionCompiler.reportMessages(warnings(options, optionList))

      return options.right()
   }

   /**
    * Rules that depend on more than one option being present.
    */
   private fun crossOptionErrors(
      options: CollectionOptions,
      optionList: TaxiParser.CollectionOptionListContext
   ): List<CompilationError> {
      val errors = mutableListOf<CompilationError>()

      if (options.after != null && options.before != null) {
         errors += CompilationError(
            optionList.toCompilationUnit(),
            "Collection options 'after' and 'before' are mutually exclusive and may not be combined."
         )
      }
      if ((options.after != null || options.before != null) && options.offset != null) {
         errors += CompilationError(
            optionList.toCompilationUnit(),
            "Cursor pagination ('after'/'before') may not be combined with 'offset'."
         )
      }
      return errors
   }

   private fun warnings(
      options: CollectionOptions,
      optionList: TaxiParser.CollectionOptionListContext
   ): List<CompilationError> {
      val warnings = mutableListOf<CompilationError>()

      if (options.offset != null && options.orderBy.isEmpty()) {
         warnings += CompilationError(
            optionList.toCompilationUnit(),
            "'offset' used without 'orderBy'; result windows may not be stable.",
            severity = Severity.WARNING
         )
      }
      return warnings
   }
}

/**
 * A tooling-facing description of a single collection option (eg for language-server completion / hover).
 * Produced by [CollectionOptionsCompiler.vocabulary].
 */
data class CollectionOptionSpec(
   /** The taxi keyword that selects this option (eg `limit`). */
   val name: String,
   /** A one or two sentence, human-readable description of what the option does. */
   val description: String,
   /** A short description of the value the option expects (eg `"Int expression"`). */
   val valueDescription: String
)
