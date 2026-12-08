package lang.taxi

import lang.taxi.messages.Severity
import lang.taxi.types.CompilationUnit
import lang.taxi.types.Type
import lang.taxi.utils.log
import org.antlr.v4.runtime.*


object ErrorMessages {
   @Deprecated("Use Errors.unresolvedType()")
   fun unresolvedType(type: String) = "$type is not defined"
}

enum class ErrorCodes(val errorCode: String) {
   UNRESOLVED_TYPE("UnresolvedType"),

   // Concepts
   CONCEPT_MEMBER_INVALID_TYPE("CONCEPT_MEMBER_INVALID_TYPE"),
   CONCEPT_DUPLICATE_MEMBER("CONCEPT_DUPLICATE_MEMBER"),
   CONCEPT_INHERITS_NON_CONCEPT("CONCEPT_INHERITS_NON_CONCEPT"),
   CONCEPT_NOT_CONSTRUCTIBLE("CONCEPT_NOT_CONSTRUCTIBLE"),
   CONCEPT_NOT_EXTENSIBLE("CONCEPT_NOT_EXTENSIBLE"),
   CONCEPT_GENERICS_UNSUPPORTED("CONCEPT_GENERICS_UNSUPPORTED"),
   CONCEPT_RESTRICTION_NOT_A_RELATIONSHIP("CONCEPT_RESTRICTION_NOT_A_RELATIONSHIP"),
   CONCEPT_MEMBER_CARDINALITY_CONFLICT("CONCEPT_MEMBER_CARDINALITY_CONFLICT"),
   CONCEPT_MEMBER_WIDENED("CONCEPT_MEMBER_WIDENED"),
   CONCEPT_RESTRICTION_WIDENS_TARGET("CONCEPT_RESTRICTION_WIDENS_TARGET"),
   CONCEPT_RESTRICTION_WIDENS_CARDINALITY("CONCEPT_RESTRICTION_WIDENS_CARDINALITY"),
   CONCEPT_RESTRICTION_CONFLICT("CONCEPT_RESTRICTION_CONFLICT"),

   // Models satisfying concepts
   CONCEPT_NOT_SATISFIED("CONCEPT_NOT_SATISFIED"),
   CONCEPT_MEMBER_AMBIGUOUS("CONCEPT_MEMBER_AMBIGUOUS"),
   CONCEPT_MEMBER_NAME_AMBIGUOUS("CONCEPT_MEMBER_NAME_AMBIGUOUS"),
   SATISFIES_INVALID_TARGET("SATISFIES_INVALID_TARGET"),
   SATISFIES_ON_SCALAR("SATISFIES_ON_SCALAR"),
   MEMBER_BINDING_UNDECLARED_CONCEPT("MEMBER_BINDING_UNDECLARED_CONCEPT"),
   MEMBER_BINDING_TYPE_MISMATCH("MEMBER_BINDING_TYPE_MISMATCH"),
   MEMBER_BINDING_DUPLICATE("MEMBER_BINDING_DUPLICATE"),
   MEMBER_BINDING_WITHOUT_SATISFIES("MEMBER_BINDING_WITHOUT_SATISFIES"),
   MEMBER_BINDING_ON_GATHER("MEMBER_BINDING_ON_GATHER"),
   MEMBER_BINDING_INVALID_TARGET("MEMBER_BINDING_INVALID_TARGET"),

   // Intents
   INTENT_INPUT_INVALID_TYPE("INTENT_INPUT_INVALID_TYPE"),
   INTENT_OUTPUT_INVALID_TYPE("INTENT_OUTPUT_INVALID_TYPE"),
   INTENT_DUPLICATE_INPUT_TYPE("INTENT_DUPLICATE_INPUT_TYPE"),
   INTENT_UNSUPPORTED_PARAMETER_FORM("INTENT_UNSUPPORTED_PARAMETER_FORM"),

   // Operations satisfying intents
   SATISFIES_NON_INTENT("SATISFIES_NON_INTENT"),
   INTENT_NOT_SATISFIED("INTENT_NOT_SATISFIED"),
   INTENT_SCOPE_MISMATCH("INTENT_SCOPE_MISMATCH"),
   UNCHECKED_CONTRACT_REASON_REQUIRED("UNCHECKED_CONTRACT_REASON_REQUIRED"),
   UNCHECKED_CONTRACT_WARNING("UNCHECKED_CONTRACT_WARNING"),
   UNCHECKED_CONTRACT_WITHOUT_SATISFIES("UNCHECKED_CONTRACT_WITHOUT_SATISFIES"),

   // Relationships
   RELATIONSHIP_INVALID_SOURCE("RELATIONSHIP_INVALID_SOURCE"),
   RELATIONSHIP_INVALID_TARGET("RELATIONSHIP_INVALID_TARGET"),
   RELATIONSHIP_BODY_UNSUPPORTED("RELATIONSHIP_BODY_UNSUPPORTED"),
   RELATIONSHIP_WITHOUT_PARTICIPANTS("RELATIONSHIP_WITHOUT_PARTICIPANTS"),

   // Models realising relationships
   RELATIONSHIP_SOURCE_NOT_SATISFIED("RELATIONSHIP_SOURCE_NOT_SATISFIED"),
   RELATIONSHIP_TARGET_NOT_SATISFIED("RELATIONSHIP_TARGET_NOT_SATISFIED"),
   RELATIONSHIP_TARGET_CARDINALITY_MISMATCH("RELATIONSHIP_TARGET_CARDINALITY_MISMATCH"),
   RELATIONSHIP_TARGET_AMBIGUOUS("RELATIONSHIP_TARGET_AMBIGUOUS"),
   RELATIONSHIP_BINDING_WITHOUT_SATISFIES("RELATIONSHIP_BINDING_WITHOUT_SATISFIES"),
   RELATIONSHIP_BINDING_TARGET_MISMATCH("RELATIONSHIP_BINDING_TARGET_MISMATCH"),
   RELATIONSHIP_BINDING_DUPLICATE("RELATIONSHIP_BINDING_DUPLICATE"),

   // Loading a project self-contained, as it's published: something it reaches for outside the package
   NOT_SELF_CONTAINED("NOT_SELF_CONTAINED"),

   // Queries
   QUERY_CALL_TARGET_NOT_INTENT("QUERY_CALL_TARGET_NOT_INTENT"),
   QUERY_INTENT_NO_PROVIDER("QUERY_INTENT_NO_PROVIDER"),
   QUERY_INTENT_AMBIGUOUS("QUERY_INTENT_AMBIGUOUS"),
   CONCEPT_MEMBER_NOT_FOUND("CONCEPT_MEMBER_NOT_FOUND"),
   RELATIONSHIP_NOT_CALLABLE("RELATIONSHIP_NOT_CALLABLE"),
   TRAVERSAL_SCALAR_AFTER_COLLECTION("TRAVERSAL_SCALAR_AFTER_COLLECTION"),
   TRAVERSAL_CARDINALITY_MISMATCH("TRAVERSAL_CARDINALITY_MISMATCH"),
   RELATIONSHIP_TRAVERSAL_UNTYPED("RELATIONSHIP_TRAVERSAL_UNTYPED"),
}

object Errors {
   fun typeMismatch(valueType: Type, receiverType: Type, token: ParserRuleContext): CompilationError {
      return CompilationError(
         token.toCompilationUnit(),
         "Type mismatch. Type of ${valueType.toQualifiedName().parameterizedName} is not assignable to type ${receiverType.toQualifiedName().parameterizedName}"
      )
   }

   fun unresolvedTypeMessage(type: String) =
      "$type is not a defined type. Was expecting to see a recognized type name here"

   fun unresolvedType(type: String, compilationUnit: CompilationUnit): CompilationError {
      return CompilationError(
         compilationUnit,
         unresolvedTypeMessage(type),
         errorCode = ErrorCodes.UNRESOLVED_TYPE.errorCode
      )
   }

   /**
    * An error carrying one of the [ErrorCodes], so tooling and tests can identify it
    * without relying on the message text.
    */
   fun withCode(
      errorCode: ErrorCodes,
      message: String,
      compilationUnit: CompilationUnit,
      severity: Severity = Severity.ERROR
   ): CompilationError {
      return CompilationError(compilationUnit, message, severity = severity, errorCode = errorCode.errorCode)
   }

   /**
    * Reported when a concept is used somewhere a value would have to be created, such as a field or a parameter.
    * [usage] describes where it was used - eg: "a model field type"
    */
   fun conceptNotConstructible(conceptName: String, usage: String, compilationUnit: CompilationUnit): CompilationError {
      return withCode(
         ErrorCodes.CONCEPT_NOT_CONSTRUCTIBLE,
         "$conceptName is a concept, so it can't be used as $usage, as values of a concept can't be created. Use a model that satisfies $conceptName instead",
         compilationUnit
      )
   }
}

class CollectingErrorListener(private val sourceName: String, private val listener: TokenCollator) :
   BaseErrorListener() {


   val errors: MutableList<CompilationError> = mutableListOf()
   override fun syntaxError(
      recognizer: Recognizer<*, *>, offendingSymbol: Any,
      line: Int, charPositionInLine: Int,
      msg: String, e: RecognitionException?
   ) {

//      var sourceName = recognizer.inputStream.sourceName
//      if (!sourceName.isEmpty()) {
//         sourceName = String.format("%s:%d:%d: ", sourceName, line, charPositionInLine)
//      }
      when {
         e is NoViableAltException && offendingSymbol is Token -> errors.add(
            CompilationError(
               offendingSymbol,
               "Syntax error at '${e.offendingToken.text}'.  That's all we know.",
               sourceName
            )
         )

         offendingSymbol is Token -> errors.add(CompilationError(offendingSymbol, msg, sourceName))
         else -> log().error("Unhandled error situation - offending symbol was not a token")
      }
   }
}
