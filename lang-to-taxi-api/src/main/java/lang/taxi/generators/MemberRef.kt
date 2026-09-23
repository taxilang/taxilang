package lang.taxi.generators

import lang.taxi.types.ParameterizedName

/**
 * Names a member of the generated Taxi - a type, a field of a type, a service, an operation,
 * or an operation's parameter or return type - without holding the generated object. Keys
 * what generators record about members: where each came from ([SourceMap.locations]) and
 * how each was typed ([GeneratedTaxiCode.typeRecommendations]), so that a consumer that only has the
 * generated text (Orbital's importer) can still refer to them.
 */
sealed interface MemberRef {
   data class TypeRef(val typeName: ParameterizedName) : MemberRef
   data class FieldRef(val typeName: ParameterizedName, val fieldName: String) : MemberRef
   data class ServiceRef(val serviceName: ParameterizedName) : MemberRef
   data class OperationRef(val serviceName: ParameterizedName, val operationName: String) : MemberRef
   data class OperationParameterRef(val serviceName: ParameterizedName, val operationName: String, val parameterName: String) :
      MemberRef

   data class OperationReturnRef(val serviceName: ParameterizedName, val operationName: String) : MemberRef
}

/**
 * The member's own name: a field's or parameter's name, an operation's for its return type,
 * or the short name of a type or service.
 */
val MemberRef.memberName: String
   get() = when (this) {
      is MemberRef.TypeRef -> typeName.substringAfterLast('.')
      is MemberRef.FieldRef -> fieldName
      is MemberRef.ServiceRef -> serviceName.substringAfterLast('.')
      is MemberRef.OperationRef -> operationName
      is MemberRef.OperationParameterRef -> parameterName
      is MemberRef.OperationReturnRef -> operationName
   }
