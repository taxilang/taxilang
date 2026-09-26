package lang.taxi

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import lang.taxi.compiler.SymbolKind
import lang.taxi.functions.Function
import lang.taxi.functions.stdlib.stdLibName
import lang.taxi.services.ConsumedOperation
import lang.taxi.services.Service
import lang.taxi.services.ServiceDefinition
import lang.taxi.stdlib.StdLibSchema
import lang.taxi.types.*
import lang.taxi.utils.toEither
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.Token

class TypeSystem internal constructor(private val importedTokens: ImportedTokens) : TypeProvider {

   constructor(importedTokens: List<ImportableToken>) : this(ImportedTokens.of(importedTokens))

   // The tokens compiled here are registered on top of the primitives and the symbols of the
   // documents being imported, in the order they'd have been registered in a single tree.
   val symbolTree = SymbolTree(listOf(SymbolTree.primitives) + importedTokens.symbolTrees)


   private val compiledTokens = mutableMapOf<String, ImportableToken>()
   private val referencesToUnresolvedTypes = mutableMapOf<String, Token>()
   private val serviceDefinitionMap = mutableMapOf<String, ServiceDefinition>()

   // Tokens compiled from the sources being compiled now, kept up to date as each one
   // is registered.
   private val compiledTokenIndex = TokenNameIndex()

   /**
    * Adds a token to [compiledTokens] and to the index of compiled tokens.
    * Call this everywhere a token is added, so that the two describe the same set.
    */
   private fun addCompiledToken(qualifiedName: String, token: ImportableToken) {
      compiledTokens[qualifiedName] = token
      compiledTokenIndex.add(qualifiedName, token)
   }

   fun tokenList(includeImportedTypes: Boolean = false): List<ImportableToken> {
      val importedTypes = if (includeImportedTypes) importedTokens.tokensByName.values.toList()
      else emptyList()
      return compiledTokens.values.toList() + importedTypes
   }

   fun typeList(includeImportedTypes: Boolean = false): List<Type> {
      return tokenList(includeImportedTypes).filterIsInstance<Type>()
   }

   fun getOrCreate(typeName: String, symbolKind: SymbolKind = SymbolKind.TYPE): ImportableToken {
      if (PrimitiveType.isPrimitiveType(typeName)) {
         return PrimitiveType.fromDeclaration(typeName)
      }
      if (isImported(typeName, symbolKind)) {
         return getImportedType(typeName)
      }

      val existing = compiledTokens[typeName]
      if (existing != null) {
         return existing as Type
      }
      val created = ObjectType.undefined(typeName)
      addCompiledToken(typeName, created)
      return created
   }

   private fun getImportedToken(name: String): ImportableToken {
      return importedTokens.tokenOrNull(name) ?:  error("Token $name not imported")
   }

   private fun getImportedService(serviceName: String): Service {
      return getImportedToken(serviceName) as Service
   }
   private fun getImportedType(typeName: String): Type {
      return getImportedToken(typeName) as Type
   }

   private fun getImportedFunction(name: String): Function {
      return getImportedToken(name) as Function
   }

   fun contains(qualifiedName: String, symbolKind: SymbolKind = SymbolKind.TYPE): Boolean {
      return isImported(qualifiedName, symbolKind) || containsCompiledToken(
         qualifiedName,
         symbolKind
      ) || PrimitiveType.isPrimitiveType(qualifiedName)
   }

   private fun containsCompiledToken(qualifiedName: String, symbolKind: SymbolKind): Boolean {
      return compiledTokens.containsKey(qualifiedName)
         && symbolKind.matches(compiledTokens.getValue(qualifiedName))
   }

   private fun isImported(qualifiedName: String, symbolKind: SymbolKind): Boolean {
      val importedToken = importedTokens.tokenOrNull(qualifiedName) ?: return false
      return symbolKind.matches(importedToken)
   }

   fun isDefined(qualifiedName: String): Boolean {
      if (!contains(qualifiedName)) return false
      compiledTokens[qualifiedName]?.let { importableToken ->
         return when (importableToken) {
            is DefinableToken<*> -> {
               val registeredType = importableToken as DefinableToken<*>
               registeredType.definition != null
            }

            else -> error("unhandled token type ${importableToken::class.simpleName}")
         }
      }
      return false
   }

   /**
    * Registers the token with the typesystem.
    * The token is returned for convenient chaining
    */
   fun <TDef : TokenDefinition, TToken : DefinableToken<TDef>> register(
      type: TToken,
      overwrite: Boolean = false
   ): TToken {
      if (compiledTokens.containsKey(type.qualifiedName)) {
         val registeredType = compiledTokens[type.qualifiedName]!! as DefinableToken<TDef>
         if (registeredType.definition != null && type.definition != null && registeredType.definition != type.definition && !overwrite) {
            throw IllegalArgumentException("Attempting to redefine type ${type.qualifiedName}")
         }
         registeredType.definition = type.definition
         if (registeredType is UserType<*, *> && type is UserType<*, *>) {
            // Nasty for-each stuff here because of generic oddness
            (type as UserType<TypeDefinition, TypeDefinition>).extensions.forEach {
               (registeredType as UserType<TypeDefinition, TypeDefinition>).addExtension(it)
            }
         }
      } else {
         symbolTree.register(type)
         addCompiledToken(type.qualifiedName, type)
      }
      return type
   }

   /**
    * Call for importable tokens that aren't DefinableTokens
    * eg: Services
    */
   fun registerToken(token: ImportableToken) {
      if (compiledTokens.containsKey(token.qualifiedName)) {
         throw IllegalArgumentException("Attempting to redefine type ${token.qualifiedName}")
      } else {
         symbolTree.register(token)
         addCompiledToken(token.qualifiedName, token)
      }

   }

   fun getTokens(
      includeImportedTypes: Boolean = false,
      predicate: (ImportableToken) -> Boolean
   ): List<ImportableToken> {
      return this.tokenList(includeImportedTypes).filter(predicate).toList()
   }

   /**
    * The tokens declared with exactly this name - the one compiled here, then the one an
    * imported document declared.  Usually there's at most one of each.
    *
    * Same result as filtering [tokenList] by name, without looking at every token.
    */
   fun tokensWithName(qualifiedName: String): List<ImportableToken> {
      return listOfNotNull(compiledTokens[qualifiedName], importedTokens.tokenOrNull(qualifiedName))
   }

   fun getTokenOrError(
      qualifiedName: String,
      context: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE
   ): Either<CompilationError, ImportableToken> {
      if (PrimitiveType.isPrimitiveType(qualifiedName)) {
         return PrimitiveType.fromDeclaration(qualifiedName).right()
      }

      if (isImported(qualifiedName, symbolKind)) {
         return getImportedToken(qualifiedName).right()
      }


      return this.compiledTokens[qualifiedName].toEither {
         CompilationError(context.start, "$qualifiedName is not defined", context.source().normalizedSourceName)
      }
   }

   fun getTypeOrError(qualifiedName: String, context: ParserRuleContext): Either<CompilationError, Type> {
      return getTokenOrError(qualifiedName, context).map { it as Type }
   }

   fun getFunctionOrError(qualifiedName: String, context: ParserRuleContext): Either<CompilationError, Function> {
      return getTokenOrError(qualifiedName, context).map { it as Function }
   }

   fun getFunction(qualifiedName: String): Function {
      return getToken(qualifiedName) as Function
   }

   fun getOperationOrError(
      qualifiedName: String,
      context: ParserRuleContext
   ): Either<CompilationError, ConsumedOperation> {
      return try {
         val serviceQualifiedName = qualifiedName.split(".").dropLast(1).joinToString(".")
         val operationName = qualifiedName.split(".").last()
         val matchedServiceDefinition = this.serviceDefinitionMap[serviceQualifiedName]
         return matchedServiceDefinition
            ?.operations
            ?.firstOrNull { opName -> opName == operationName }
            ?.let { ConsumedOperation(serviceQualifiedName, it) }
            ?.right() ?: CompilationError(
            context.start,
            "$qualifiedName is not defined",
            context.source().normalizedSourceName
         )
            .left()
      } catch (e: Exception) {
         CompilationError(context.start, "$qualifiedName is not defined", context.source().normalizedSourceName)
            .left()
      }
   }

   override fun getType(qualifiedName: String): Type {
      return getToken(qualifiedName) as Type
   }

   private fun getToken(qualifiedName: String, symbolKind: SymbolKind = SymbolKind.TYPE): ImportableToken {
      return getTokenIfPresent(qualifiedName, symbolKind)
       ?: throw UndefinedSymbolException("$qualifiedName is not defined")
   }

   private fun getTokenIfPresent(qualifiedName: String, symbolKind: SymbolKind = SymbolKind.TYPE): ImportableToken? {
      if (PrimitiveType.isPrimitiveType(qualifiedName)) {
         return PrimitiveType.fromDeclaration(qualifiedName)
      }


      if (isImported(qualifiedName, symbolKind)) {
         return when (symbolKind) {
            SymbolKind.FUNCTION -> getImportedFunction(qualifiedName)
            SymbolKind.TYPE -> getImportedType(qualifiedName)
            SymbolKind.SERVICE -> getImportedService(qualifiedName)
            SymbolKind.ANNOTATION -> getImportedType(qualifiedName)
            SymbolKind.TYPE_OR_FUNCTION -> getImportedToken(qualifiedName)
            SymbolKind.INTENT -> getImportedToken(qualifiedName)
            SymbolKind.RELATIONSHIP -> getImportedToken(qualifiedName)
            else -> error("Handling of imported symbols for kind $symbolKind is not implemented")
         }
      }

      if (this.compiledTokens.containsKey(qualifiedName) && symbolKind.matches(
            this.compiledTokens.getValue(
               qualifiedName
            )
         )
      ) {
         return this.compiledTokens[qualifiedName]
      }

      return null
   }

   fun containsUnresolvedTypes(): Boolean {
      val unresolved = unresolvedTypes()
      return unresolved.isNotEmpty()
   }

   private fun unresolvedTypes(): Set<String> {
      return compiledTokens.values
         .filter { it is ObjectType && !it.isDefined }
         .map { it.qualifiedName }.toSet()
   }

   // THe whole additionalImports thing is for when we're
   // accessing prior to compiling (ie., in the language server).
   // During normal compilation, don't need to pass anything
   fun qualify(
      namespace: Namespace,
      name: String,
      explicitImports: List<QualifiedName> = emptyList(),
      symbolKind: SymbolKind = SymbolKind.TYPE
   ): String {
      if (name.contains(".")) {
         // This is already qualified
         return name
      }
      if (PrimitiveType.isPrimitiveType(name)) {
         return PrimitiveType.fromDeclaration(name).qualifiedName
      }

      // If the type was explicitly imported, use that
      val matchedExplicitImport = explicitImports.filter { it.typeName == name }
         .distinct()
         .filter { importedName ->
            getTokenIfPresent(importedName.fullyQualifiedName, symbolKind) != null
         }
      if (matchedExplicitImport.size == 1) {
         return matchedExplicitImport.first().toString()
      }

      // If the type wasn't explicitly imported, but exists in the same namespace, then resolve to that.
      val matchesInNamespace =
         (compiledTokenIndex.inNamespace(namespace, name) + importedTokens.inNamespace(namespace, name))
            .filter { token -> symbolKind.matches(token) }
      if (matchesInNamespace.size == 1) {
         return matchesInNamespace.first().qualifiedName
      }

      // If the type in unambiguous in other import sources, then use that.
      // Note : This is original behaviour, implemented to reduce the "import" noise.
      // (ie., help the user - if we can find the type, do so).
      // However, I'm not sure it makes good sense, as compilation in a file can break
      // just by adding another type with a similar name elsewhere.
      // Keeping it for now, but should decide if this is a bad idea.
      val matchedImplicitImports = tokensNamed(name)
         .filter { symbolKind.matches(it) }
         .map { it.toQualifiedName() }
      if (matchedImplicitImports.size == 1) {
         return matchedImplicitImports.first().toString()
      } else if (matchedImplicitImports.size > 1) {
         val possibleReferences = matchedImplicitImports.joinToString { it.toString() }
         throw AmbiguousNameException("Name reference $name is ambiguous, and could refer to any of the available types $possibleReferences")
      }

      // MP 13-Sep-23: This was causing stack overflows,
      // as StdLibSchema.taxiDocument calls the compiler, which then tries to call
      // StdLibSchema.taxiDocument.
      // Also, this seems like a hack we introduced - there's no reason that the StdLibSchema
      // should be "special" in this regard.
      // Commented, lets remove if nothing breaks, or fix what does.
      // Check to see if it's present in the stdlib
//      if (StdLibSchema.taxiDocument.containsImportable(stdLibName(name).fullyQualifiedName)) {
//         return stdLibName(name).fullyQualifiedName
//      }

      if (namespace.isEmpty()) {
         return name
      }
      return "$namespace.$name"
   }

   /**
    * Every token with this short name, one per fully qualified name.
    * A compiled token replaces the imported token of the same name, and imported tokens
    * come first, which is the order the ambiguity message lists them in.
    */
   private fun tokensNamed(name: String): Collection<ImportableToken> {
      val imported = importedTokens.withName(name)
      val compiled = compiledTokenIndex.withName(name)
      if (compiled.isEmpty()) {
         return imported.values
      }
      val tokensByQualifiedName = LinkedHashMap(imported)
      tokensByQualifiedName.putAll(compiled)
      return tokensByQualifiedName.values
   }

   fun registerServiceDefinitions(serviceDefinitions: List<ServiceDefinition>) {
      serviceDefinitions.forEach { serviceDefinition ->
         serviceDefinitionMap[serviceDefinition.qualifiedName] = serviceDefinition
      }
   }

}

/**
 * Lets [TypeSystem.qualify] resolve a short name like "Person" without looking at every token
 * in the schema.  Groups tokens both by the namespace and short name they were declared
 * with, and by short name alone.
 */
internal class TokenNameIndex {
   private val byNamespaceAndName = mutableMapOf<Pair<String, String>, MutableList<ImportableToken>>()
   private val byName = mutableMapOf<String, LinkedHashMap<String, ImportableToken>>()

   fun add(qualifiedName: String, token: ImportableToken) {
      val name = token.toQualifiedName()
      byNamespaceAndName.getOrPut(name.namespace to name.typeName) { mutableListOf() }
         .add(token)
      byName.getOrPut(name.typeName) { LinkedHashMap() }[qualifiedName] = token
   }

   fun addAll(tokens: Map<String, ImportableToken>) {
      tokens.forEach { (qualifiedName, token) -> add(qualifiedName, token) }
   }

   /**
    * The tokens declared in this namespace with this short name.
    * A name declared twice appears twice.
    */
   fun inNamespace(namespace: String, name: String): List<ImportableToken> =
      byNamespaceAndName[namespace to name] ?: emptyList()

   /**
    * The tokens with this short name, whichever namespace they're in, keyed by
    * fully qualified name and in the order they were added.
    */
   fun withName(name: String): Map<String, ImportableToken> = byName[name] ?: emptyMap()
}

class AmbiguousNameException(message: String) : RuntimeException(message)
class UndefinedSymbolException(message: String) : RuntimeException(message)
