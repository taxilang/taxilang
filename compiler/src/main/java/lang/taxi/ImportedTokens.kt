package lang.taxi

import lang.taxi.types.ImportableToken

/**
 * The symbols of a single set of imported tokens, prepared for lookup: the tokens indexed
 * by name, and the part of the symbol tree that holds them.
 *
 * A compiled document prepares this once (see [TaxiDocument.importedSymbols]), and shares it
 * with every compilation that imports the document, so that starting a compilation doesn't
 * cost more as the documents being imported grow.  Nothing here changes once it's built.
 */
internal class ImportedSymbols(val tokens: Collection<ImportableToken>) {
   val tokensByName: Map<String, ImportableToken> = tokens.associateBy { it.qualifiedName }
   val symbolTree: SymbolTree = SymbolTree.shared(tokens)

   /**
    * Built the first time a short name has to be resolved against these tokens - sources
    * that only ever refer to types by their full name never need it.
    */
   val nameIndex: TokenNameIndex by lazy {
      TokenNameIndex().apply { addAll(tokensByName) }
   }
}

/**
 * The tokens a compilation can see from the documents it imports, kept as one set of symbols
 * per document so that the prepared symbols of each document can be re-used.
 */
internal class ImportedTokens private constructor(private val documents: List<ImportedSymbols>) {
   companion object {
      val NONE = ImportedTokens(emptyList())

      fun of(tokens: List<ImportableToken>): ImportedTokens {
         return if (tokens.isEmpty()) NONE else ImportedTokens(listOf(ImportedSymbols(tokens)))
      }

      /**
       * The tokens of these documents, re-using each document's prepared symbols.
       *
       * When the filter hides some of a document's symbols, that document's symbols are
       * prepared again without them, so that the hidden symbols can't be resolved.
       */
      fun forDocuments(documents: List<TaxiDocument>, importFilter: ImportSymbolFilter): ImportedTokens {
         if (documents.isEmpty()) {
            return NONE
         }
         return ImportedTokens(documents.map { document ->
            val symbols = document.importedSymbols
            if (importFilter === ImportSymbolFilters.IncludeEverything) {
               symbols
            } else {
               val visible = symbols.tokens.filter { token -> importFilter(token.qualifiedName, token.compilationUnits) }
               if (visible.size == symbols.tokens.size) symbols else ImportedSymbols(visible)
            }
         })
      }
   }

   /**
    * The trees to search, in the order the documents were imported, which is the order
    * their symbols would have been registered in.
    */
   val symbolTrees: List<SymbolTree> = documents.map { it.symbolTree }

   /**
    * The token with this name.  A name declared by more than one document resolves to the
    * last of them, which is how a single map built from all the imported tokens behaved.
    */
   fun tokenOrNull(name: String): ImportableToken? {
      for (index in documents.indices.reversed()) {
         documents[index].tokensByName[name]?.let { return it }
      }
      return null
   }

   /**
    * The imported tokens declared in this namespace with this short name.
    *
    * A name declared by more than one document counts once, as it would have if all the
    * imported tokens had been indexed together.
    */
   fun inNamespace(namespace: String, name: String): List<ImportableToken> {
      if (documents.size <= 1) {
         return documents.firstOrNull()?.nameIndex?.inNamespace(namespace, name) ?: emptyList()
      }
      val matches = mutableListOf<ImportableToken>()
      val matchedNames = mutableSetOf<String>()
      documents.forEach { document ->
         document.nameIndex.inNamespace(namespace, name).forEach { token ->
            if (matchedNames.add(token.qualifiedName)) {
               matches.add(token)
            }
         }
      }
      return matches
   }

   /**
    * The imported tokens with this short name, whichever namespace they're in, keyed by
    * fully qualified name and in the order the documents were imported.
    */
   fun withName(name: String): Map<String, ImportableToken> {
      if (documents.size <= 1) {
         return documents.firstOrNull()?.nameIndex?.withName(name) ?: emptyMap()
      }
      val matches = LinkedHashMap<String, ImportableToken>()
      documents.forEach { document -> matches.putAll(document.nameIndex.withName(name)) }
      return matches
   }

   /**
    * Every imported token, one per name, in the order the documents were imported.
    * Only needed when something wants to look at all of them, so it's built on demand.
    */
   val tokensByName: Map<String, ImportableToken> by lazy {
      when (documents.size) {
         0 -> emptyMap()
         1 -> documents.single().tokensByName
         else -> {
            val merged = LinkedHashMap<String, ImportableToken>()
            documents.forEach { merged.putAll(it.tokensByName) }
            merged
         }
      }
   }
}
