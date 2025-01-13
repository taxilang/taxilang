package lang.taxi.utils

import arrow.core.Either
import arrow.core.getOrHandle
import arrow.core.left
import arrow.core.right

/**
 * Processes a collection of inputs, applying a transformation callback to each element.
 * The callback returns an `Either` representing either a successful result (`Right`)
 * or an error (`Left`).
 *
 * - If all elements are successfully processed, the function returns a `Right` containing
 *   the list of processed results.
 * - If an error is encountered, the function immediately stops processing and returns
 *   a `Left` containing the first encountered error.
 *
 * @param TInput The type of input elements in the collection.
 * @param TError The type of error that can occur during processing.
 * @param TOutput The type of successfully processed elements.
 * @param processor A function that takes an input of type `TInput` and returns an `Either`
 *                 of type `TError` (error) or `TOutput` (success).
 * @return An `Either` containing either the first encountered error (`Left`) or the list
 *         of successfully processed elements (`Right`).
 *
 * Example usage:
 * ```
 * val inputs = listOf(1, 2, 3, 4)
 * val result = inputs.processAllOrFirstError { input ->
 *     if (input % 2 == 0) input.right()
 *     else "Error: Odd number found: $input".left()
 * }
 *
 * // Result: Left("Error: Odd number found: 1")
 * ```
 */
fun <TInput, TError, TOutput> List<TInput>.processAllOrFirstError(
   processor: (TInput) -> Either<TError, TOutput>
): Either<TError, List<TOutput>> {
   val processed = mutableListOf<TOutput>()
   return this
      .asSequence()
      .map { input ->
         processor(input).map {
            processed.add(it)
            processed.toList()
         }
      }
      .firstOrNull { it.isLeft() } ?: processed.toList().right()
}

fun <A,B> Either<A,B>.getOrThrow(message:String = "Unhandled failure of Either"):B {
   return this.getOrHandle { error(message) }
}
fun <A, B> List<Either<A, B>>.invertEitherList(): Either<List<A>, List<B>> {
   val mapLeft = this.any { it.isLeft() }
   val values = this.mapNotNull { either ->
      when (either) {
         is Either.Left -> if (mapLeft) either.value else null
         is Either.Right -> if (!mapLeft) either.value else null
      }
   }
   // Almost certainly a smarter way to do this.
   return if (mapLeft) {
      (values as List<A>).left()
   } else {
      (values as List<B>).right()
   }
}

fun <L, R> R?.toEither(valueIfNull: () -> L): Either<L, R> {
   return if (this == null) {
      (valueIfNull()).left()
   } else {
      this.right()
   }
}

fun <L, R> R?.toEither(valueIfNull: L): Either<L, R> {
   return if (this == null) {
      (valueIfNull).left()
   } else {
      this.right()
   }
}

fun <A, B> Either<A, B>.leftOr(default: A): A {
   return when (this) {
      is Either.Left -> this.value
      is Either.Right -> default
   }
}

// Equivalent methods, I always forget which to call.
fun <A, B> Either<A, B>.leftOrNull(): A? = errorOrNull()
fun <A, B> Either<A, B>.errorOrNull(): A? {
   return when (this) {
      is Either.Left -> this.value
      is Either.Right -> null
   }
}

fun <A, B> Either<List<List<A>>, B>.flattenErrors(): Either<List<A>, B> {
   return this.mapLeft { it.flatten() }
}

fun <A, B> Either<A, B>.wrapErrorsInList(): Either<List<A>, B> {
   return this.mapLeft { listOf(it) }
}

fun <E,A,E2> Either<E,A>.flatMapLeft(transform: (E) -> Either<E2,A>):Either<E2,A> {
   return when (this) {
      is Either.Left -> transform(this.value)
      is Either.Right -> this
   }
}
