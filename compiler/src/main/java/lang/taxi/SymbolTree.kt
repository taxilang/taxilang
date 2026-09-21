package lang.taxi

import arrow.core.Either
import arrow.core.getOrElse
import arrow.core.left
import arrow.core.right
import lang.taxi.compiler.TokenProcessor
import lang.taxi.compiler.CircularReferenceException
import lang.taxi.types.DefinableToken
import lang.taxi.types.HasChildSymbols
import lang.taxi.types.ImportableToken
import lang.taxi.types.Named
import lang.taxi.types.NamespaceToken
import lang.taxi.types.PrimitiveType
import lang.taxi.types.toQualifiedName
import lang.taxi.utils.createCompilationError
import lang.taxi.utils.flatMapLeft
import lang.taxi.utils.takeHead
import org.antlr.v4.runtime.ParserRuleContext
import java.util.concurrent.ConcurrentHashMap

private object TreeRootNode : Named {
   override val qualifiedName: String = ""
}

class SymbolTree(
   /**
    * Symbols that were registered before anything in this tree - the primitives, and the
    * symbols of the documents being imported.  They are searched before the symbols
    * registered here, in the order given, which is the order a single tree containing
    * everything would have resolved them in.
    */
   parents: List<SymbolTree> = emptyList()
) {
   companion object {
      fun withPrimitives(): SymbolTree {
         val tree = SymbolTree()
         PrimitiveType.values().forEach {
            tree.register(it)
         }
         return tree
      }

      /**
       * The primitive types, in a tree that nothing can register into, so that every
       * compile can share it.
       */
      internal val primitives: SymbolTree by lazy { withPrimitives().asSharedTree() }

      /**
       * Builds a tree holding these symbols which nothing can register into, so that it
       * can be shared by every compile that imports them.
       */
      internal fun shared(symbols: Iterable<ImportableToken>): SymbolTree {
         return SymbolTree().registerAll(symbols).asSharedTree()
      }
   }

   private val root = SymbolTreeNode("", TreeRootNode)
   private val symbolsByName = ConcurrentHashMap<String, Named>()

   /**
    * Every tree to search, in the order symbols were registered: the parents first, then
    * this tree.  A symbol registered earlier wins, which is how a single tree behaved.
    */
   private val searchOrder: List<SymbolTree> = parents.flatMap { it.searchOrder } + this

   /**
    * True once this tree is shared between compiles.  Shared trees are read-only, as
    * registering into one would change what other compiles can see.
    */
   private var shared: Boolean = false

   private fun asSharedTree(): SymbolTree {
      shared = true
      return this
   }

   fun registerAll(symbols: Iterable<ImportableToken>): SymbolTree {
      symbols.forEach { register(it) }
      return this
   }

   fun register(symbol: ImportableToken): SymbolTree {
      check(!shared) { "Cannot register ${symbol.qualifiedName}, as this set of symbols is shared with other compilations" }
      val nameParts = symbol.qualifiedName.split(".")
      val (head, remaining) = nameParts.takeHead()
      val existing = symbolsByName.putIfAbsent(symbol.qualifiedName, symbol)
      if (existing != null) {
         // Is this a problem?
//         error("Attempt to redefine symbol ${symbol.qualifiedName}")
      }
      doRegister(head, remaining, symbol, root)
      return this
   }

   private fun doRegister(
      namePart: String,
      remaining: List<String>,
      symbol: ImportableToken,
      parent: SymbolTreeNode
   ): SymbolTreeNode {
      val thisTreeNode = parent.children.getOrPut(namePart) {
         val tokenValue = if (remaining.isNotEmpty()) {
            val qualifiedName = joinNameParts(parent.node, namePart)
            NamespaceToken(qualifiedName)
         } else {
            symbol
         }
         SymbolTreeNode(namePart, tokenValue)
      }
      return if (remaining.isEmpty()) {
         thisTreeNode
      } else {
         val (next, nextRemaining) = remaining.takeHead()
         doRegister(next, nextRemaining, symbol, thisTreeNode)
      }
   }

   /**
    * How many parts of [nameParts] this tree alone can follow, and the node it stopped at.
    */
   private fun descend(nameParts: List<String>): Pair<SymbolTreeNode, Int> {
      var node = root
      var depth = 0
      while (depth < nameParts.size) {
         node = node.children[nameParts[depth]] ?: break
         depth++
      }
      return node to depth
   }

   /**
    * Finds the node matching the most parts of [name], looking in every tree being searched.
    * When two trees match the same number of parts, the earlier one wins - that's the symbol
    * that was registered first.
    */
   private fun findMostSpecificTreeNode(name: String): TreeMatch {
      val nameParts = name.split(".")
      var matchedNode = root
      var matchedDepth = 0
      for (tree in searchOrder) {
         if (matchedDepth == nameParts.size) {
            // Matched the whole name already, and an earlier tree wins, so there's
            // nothing left to look for.
            break
         }
         val (node, depth) = tree.descend(nameParts)
         if (depth > matchedDepth) {
            matchedNode = node
            matchedDepth = depth
         }
      }
      return if (matchedDepth == nameParts.size) {
         TreeMatch(matchedNode, TextFragmentWithCompiledToken(name, matchedNode.node), emptyList(), matchedDepth)
      } else {
         // Couldn't match any further, so matchedNode is the most specific node we could find
         // (could be the root).  Return it, along with the remaining parts of the requested name.
         TreeMatch(
            matchedNode,
            TextFragmentWithCompiledToken(nameParts.subList(0, matchedDepth).joinToString("."), matchedNode.node),
            nameParts.subList(matchedDepth, nameParts.size),
            matchedDepth
         )
      }
   }

   /**
    * The symbol registered with this exact name, from the first tree that has one.
    */
   private fun findSymbol(name: String): Named? {
      searchOrder.forEach { tree ->
         tree.symbolsByName[name]?.let { return it }
      }
      return null
   }

   private fun resolveViaImports(
      nameToMatch: String,
      currentNamespace: String,
      imports: List<String>
   ): Either<String,TextFragmentWithCompiledToken> {
      // MP 12-Oct
      // don't try to resolve multi-part tokens here.
      // If it's a fully-qualified name (foo.bar.Person), it's not going to resolve as an import.
      // If it's reference with properties and extension-functions, (eg: Countries.NZ.flagColour())
      // you need to handle & iterate the remaining tokens.
      if (nameToMatch.contains(".")) {
         return "An internal error occurred: Symbol '$nameToMatch' should only attempt to resolve a single symbol via imports".left()
      }

      // Is the name imported?
      val matchedByImport = imports.filter { it.endsWith(nameToMatch) }
         .singleOrNull()?.let { matchingImport ->
            findSymbol(matchingImport) ?:
            return ErrorMessages.unresolvedType(nameToMatch).left()
         }
      if (matchedByImport != null) {
         return TextFragmentWithCompiledToken(nameToMatch, matchedByImport).right()
      }

      // Is the name unambiguous?

      val matchesByName = symbolsEndingWithName(nameToMatch)
      if (matchesByName.size == 1) {
         return TextFragmentWithCompiledToken(nameToMatch,matchesByName.single()).right()
      }

      // Does the symbol exist in the same namespace?
      // If so, no imports are neccessary
      val matchesInNamespace = symbolsEndingWithName(
         joinNameParts(currentNamespace, nameToMatch)
      )
      if (matchesInNamespace.size == 1) {
         return TextFragmentWithCompiledToken(nameToMatch,matchesInNamespace.single()).right()
      }

      // Not sure what else to try - give up
      return ErrorMessages.unresolvedType(nameToMatch).left()
   }

   private fun symbolsEndingWithName(searchName: String): List<Named> {
      if (searchOrder.size == 1) {
         return this.symbolsByName.values.filter { endsWithName(it, searchName) }
      }
      // A name that's registered in more than one of the trees being searched appears once,
      // using the symbol from the tree it was registered in first.
      val matches = mutableListOf<Named>()
      val matchedNames = mutableSetOf<String>()
      searchOrder.forEach { tree ->
         tree.symbolsByName.values.forEach { symbol ->
            if (endsWithName(symbol, searchName) && matchedNames.add(symbol.qualifiedName)) {
               matches.add(symbol)
            }
         }
      }
      return matches
   }

   private fun endsWithName(symbol: Named, searchName: String): Boolean {
      return symbol.qualifiedName == searchName || symbol.qualifiedName.toQualifiedName().typeName == searchName
   }

   private fun joinNameParts(parent: Named, namePart: String): String {
      val parentName = parent.toQualifiedName().fullyQualifiedName
      return if (parentName.isEmpty()) { // empty when it's the root
         namePart
      } else {
         joinNameParts(parentName, namePart)
      }
   }

   private fun joinNameParts(a: String, b: String): String {
      return if (a.isEmpty()) {
         b
      } else {
         listOf(a, b).joinToString(".")
      }
   }

   /**
    * Requests the token processor to compile the referenced token, if it hasn't yet
    * been compiled.
    */
   private fun compileIfRequired(
      token: TextFragmentWithCompiledToken,
      tokenProcessor: TokenProcessor,
      context: ParserRuleContext,
      // If false, this method does nothing.
      // Only here to simplify call chains.
      shouldCompile: Boolean = true
   ): Either<List<CompilationError>, TextFragmentWithCompiledToken> {
      if (!shouldCompile) {
         return token.right()
      }
      return if (token.value is DefinableToken<*> && !token.value.isDefined) {
         tokenProcessor.compile(token.value, context).map { compiledToken ->
            if (!compiledToken.isDefined) {
               return listOf(CompilationError(
                  context.toCompilationUnit(),
                  "A circular reference was encountered when compiling ${token.value.qualifiedName}",
                  throwable = CircularReferenceException(compiledToken)
                  )).left()
            } else {
               token.copy(value = compiledToken)
            }
         }
      } else {
         token.right()
      }
   }

   fun getBestMatch(requestedName: String, currentNamespace: String, imports: List<String>): Pair<TextFragmentWithCompiledToken, List<String>> {
      val match = findMostSpecificTreeNode(requestedName)
      if (match.matchedNothing) {
         // MP 12:Oct
         // If the name to match is many parts, just try to match the first part,
         // Here's the rationale
         // If it's a namespace declaration, the reference is already absolute, so we
         // don't need to try to resolve via imports.
         // However, it could be the first token in a many-part statement (eg., Enum.Property.ExtensionFunction())
         // We only want to resolve the first part of that for now.
         val nameParts = requestedName.split(".")
         resolveViaImports(nameParts.first(), currentNamespace, imports)
            .map { resolved ->
               return resolved to nameParts.drop(1)
            }
      }
      return match.matchedToken to match.unmatchedNameParts
   }

   fun getSymbol(
      requestedName: String,
      currentNamespace: String = "",
      imports: List<String> = emptyList(),
      context: ParserRuleContext,
      // We need the token processor, as if we hit any symbols
      // that aren't yet compiled, we'll need to process them before
      // we can navigate into their child symbols.
      tokenProcessor: TokenProcessor,
      compileIfRequired: Boolean = true
   ): Either<List<CompilationError>, List<TextFragmentWithCompiledToken>> {
      val match = findMostSpecificTreeNode(requestedName)
      if (match.unmatchedNameParts.isEmpty()) {
         return listOf(TextFragmentWithCompiledToken(requestedName, match.node.node)).right()
      }

      if (match.matchedNothing) {
         val resolvedViaImports = resolveViaImports(
            match.unmatchedNameParts.first(),
            currentNamespace,
            imports
         ).getOrElse { return context.createCompilationError(it) }
         val remainingNameParts = match.unmatchedNameParts.drop(1)
         return if (remainingNameParts.isEmpty()) {
            listOf(resolvedViaImports).right()
         } else {
            resolveMember(resolvedViaImports, remainingNameParts, currentNamespace, imports, tokenProcessor, context, compileIfRequired)
         }
      } else {
         return resolveMember(match.matchedToken, match.unmatchedNameParts, currentNamespace, imports, tokenProcessor, context, compileIfRequired)
      }
   }

   /**
    * Resolves a list of strings to a member, considering imported values
    * for things like extension functions.
    *
    * There is a conflict in how implicit lookups are performed,
    * as both extension functions and enum defaults attempt to provide
    * behaviour for non-defined values.
    *
    * Therefore, for enums the following order-of-precedence exists:
    *  - Explicit values defined on an enum
    *  - Extension functions, matched by imported name (or declared in the same namespace)
    *  - Default values on the enum
    *  - Throw an error
    *
    */
   private fun resolveMember(
      named: TextFragmentWithCompiledToken,
      remainingNameParts: List<String>,
      currentNamespace: String,
      imports: List<String>,
      tokenProcessor: TokenProcessor,
      context: ParserRuleContext,
      compileIfRequired: Boolean
   ): Either<List<CompilationError>, List<TextFragmentWithCompiledToken>> {
      // If it has members (eg., operations, fields, enum values)
      // resolve that
      return remainingNameParts.fold(listOf(named)) { acc, name ->
         val last = compileIfRequired(acc.last(), tokenProcessor, context, compileIfRequired)
            .getOrElse { return it.left() }
         when (last.value) {
            is HasChildSymbols<*> -> {
               val resolvedMember = resolveTokenAsMember(last.value, name, currentNamespace, imports)
                  .getOrElse { return context.createCompilationError(it) }
               acc + resolvedMember
            }

            is NamespaceToken -> {
               val combinedToken = listOf(last.text, name).joinToString(".")
               val symbol = findSymbol(combinedToken)
               if (symbol != null) {
                  val resolvedMember = TextFragmentWithCompiledToken(combinedToken, symbol)
                  acc + resolvedMember
               } else {
                  return context.createCompilationError(ErrorMessages.unresolvedType(combinedToken))
               }
            }

            else -> {
               // It doesn't have any members.
               // Attempt to look up the member via an import.
               // This is really only allowable if the member
               // is an extension function
               resolveViaImports(
                  name,
                  currentNamespace,
                  imports
               ).map { importLookup ->
                  acc + importLookup
               }.getOrElse { return context.createCompilationError(it) }
            }
         }
      }.right()
   }

   private fun resolveTokenAsMember(
      tokenWithMembers: HasChildSymbols<*>,
      name: String,
      currentNamespace: String,
      imports: List<String>
   ): Either<String, TextFragmentWithCompiledToken> {
      val resolvedMember = tokenWithMembers.getMember(name, permitImplicitResolution = false)
         .map { resolvedMember -> TextFragmentWithCompiledToken(name, resolvedMember) }
         .flatMapLeft { error ->
            // It wasn't available as an explicit value on the member (but might be an implicit value - like an enum default)
            // First, check if this is resolved via imports (ie., is it an extension function?)
            resolveViaImports(
               name,
               currentNamespace,
               imports
            )
         }.flatMapLeft {
            // The parent didn't have a member matching the
            // requested name, and we coulnd't resolve it as an extension function
            // Try now using implicit resolution (ie., default values)
            // If this fails, we give up.
            tokenWithMembers.getMember(name, permitImplicitResolution = true)
               .map { resolvedMember -> TextFragmentWithCompiledToken(name, resolvedMember) }
         }.getOrElse { errorMessage ->
            return errorMessage.left()
         }
      return resolvedMember.right()
   }
}

/**
 * The closest match found for a requested name: the node it matched, the text that matched,
 * and the parts of the name that didn't match.
 */
private class TreeMatch(
   val node: SymbolTreeNode,
   val matchedToken: TextFragmentWithCompiledToken,
   val unmatchedNameParts: List<String>,
   /**
    * How many parts of the requested name matched.  Zero means the match is the root of
    * the tree, ie. nothing matched.
    */
   matchedNameParts: Int
) {
   val matchedNothing: Boolean = matchedNameParts == 0
}


/**
 * Models a single text part, mapped to a compiled token (Named),
 * and it's children.
 *
 * Eg:
 * com.foo.bar.Person would be 3 namespace nodes and a Type node.
 *
 * This class models the individual name parts as seen by the compiler.
 *
 *
 */
private data class SymbolTreeNode(
   val text: String,
   val node: Named,
   val children: ConcurrentHashMap<String, SymbolTreeNode> = ConcurrentHashMap()
)

/**
 * Contains the text of a compiled statement,
 * mapped to the fully qualified token that the text represents
 *
 * This class is returned when looking up values against a syntax tree.
 *
 * For example:
 *  - com.foo.bar.Person would be a single node.
 *  - Person (when in the namespace of com.foo.bar)
 *  - Person, when an import exists
 *
 *  etc
 */
data class TextFragmentWithCompiledToken(
   val text: String,
   // Named, not ImportableToken as a namespace isn't
   // importable
   val value: Named
)
