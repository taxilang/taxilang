package lang.taxi

import arrow.core.Either
import arrow.core.getOrHandle
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.common.collect.Table
import lang.taxi.TaxiParser.ExpressionGroupContext
import lang.taxi.compiler.SymbolKind
import lang.taxi.compiler.TokenProcessor
import lang.taxi.expressions.Expression
import lang.taxi.linter.Linter
import lang.taxi.linter.LinterRuleConfiguration
import lang.taxi.linter.toLinterRules
import lang.taxi.messages.Severity
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.TaxiPackageLoader
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiPackageSources
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.query.TaxiQlQuery
import lang.taxi.sources.SourceCode
import lang.taxi.sources.SourceLocation
import lang.taxi.toggles.FeatureToggle
import lang.taxi.types.*
import lang.taxi.utils.log
import org.antlr.v4.runtime.*
import org.antlr.v4.runtime.misc.Interval
import org.antlr.v4.runtime.tree.ParseTree
import org.taxilang.packagemanager.PackageManager
import java.io.File
import java.io.Serializable
import java.nio.file.Path
import java.util.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.ExperimentalTime
import kotlin.time.measureTimedValue

object Namespaces {
   const val DEFAULT_NAMESPACE = ""
}

fun ParserRuleContext?.toCompilationUnit(
   /**
    * Creates a standalone source file, containing the source and namespaces for the
    * dependent types.
    */
   dependantTypeNames: List<QualifiedName> = emptyList(),

   /**
    * Looks in the source file declaring this context, and grabs all the imports
    */
   includeImportsPresentInFile: Boolean = false,

   ): CompilationUnit {
   return if (this == null) {
      CompilationUnit.unspecified()
   } else {
      val rawSource = this.source().let { src ->
         if (includeImportsPresentInFile && this.importsInFile().isNotEmpty()) {
            val imports = this.importsInFile().joinToString("\n") { "import ${it.fullyQualifiedName}" }
            return@let src.copy(content = listOf(imports, src.content).joinToString("\n\n"))
         } else src
      }
      // MP: 21-May-24
      // Unclear where this standalone source is used.
      // However, this is breaking user-provided formatting when saving queries
      // If nothing is actually using this, let's remove it. Otherwise, document why we need this.
//      val standalone = rawSource.makeStandalone(this.findNamespace(), dependantTypeNames),
      return CompilationUnit(
         rawSource,
         SourceLocation(this.start.line, this.start.charPositionInLine)
      )
   }
}


fun ParserRuleContext?.toCompilationUnits(): List<CompilationUnit> {
   return listOf(this.toCompilationUnit())
}

typealias CompilationMessage = CompilationError

data class CompilationError(
   val line: Int,
   val char: Int,
   val detailMessage: String,
   val sourceName: String? = null,
   val severity: Severity = Severity.ERROR,
   val errorCode: String? = null,
   val throwable: Throwable? = null
) : Serializable {
   constructor(
      compiled: Compiled,
      detailMessage: String,
      sourceName: String = compiled.compilationUnits.first().source.sourceName,
      severity: Severity = Severity.ERROR,
      errorCode: String? = null,
      throwable: Throwable? = null
   ) : this(
      compiled.compilationUnits.firstOrNull()?.location
         ?: SourceLocation.UNKNOWN_POSITION, detailMessage, sourceName, severity, errorCode, throwable
   )

   constructor(
      compilationUnit: CompilationUnit,
      detailMessage: String,
      sourceName: String = compilationUnit.source.sourceName,
      severity: Severity = Severity.ERROR,
      errorCode: String? = null,
      throwable: Throwable? = null
   ) : this(
      compilationUnit.location, detailMessage, sourceName, severity, errorCode, throwable = throwable
   )

   constructor(
      position: SourceLocation,
      detailMessage: String,
      sourceName: String? = null,
      severity: Severity = Severity.ERROR,
      errorCode: String? = null,
      throwable: Throwable? = null
   ) : this(position.line, position.char, detailMessage, sourceName, severity, errorCode, throwable)

   constructor(
      offendingToken: Token,
      detailMessage: String,
      sourceName: String = offendingToken.tokenSource.sourceName,
      severity: Severity = Severity.ERROR,
      errorCode: String? = null,
      throwable: Throwable? = null
   ) : this(
      offendingToken.line,
      offendingToken.charPositionInLine,
      detailMessage,
      sourceName,
      severity,
      errorCode,
      throwable
   )


   override fun toString(): String = "[${severity.label}]: ${sourceName.orEmpty()}($line,$char) $detailMessage"
}

fun List<CompilationError>.errors(): List<CompilationError> = this.filter { it.severity == Severity.ERROR }
fun List<CompilationError>.warnings(): List<CompilationError> = this.filter { it.severity == Severity.WARNING }

open class CompilationException(val errors: List<CompilationError>) :
   RuntimeException(errors.joinToString("\n") { it.toString() }) {
   constructor(error: CompilationError) : this(listOf(error))
   constructor(offendingToken: Token, detailMessage: String, sourceName: String) : this(
      listOf(
         CompilationError(
            offendingToken,
            detailMessage,
            sourceName
         )
      )
   )

   override fun fillInStackTrace(): Throwable {
      // don't fill in the stack trace - it's expensive,
      // and we return these for signalling, not for exceptions
      return this
   }
}

data class DocumentStrucutreError(val detailMessage: String)
class DocumentMalformedException(val errors: List<DocumentStrucutreError>) :
   RuntimeException(errors.joinToString { it.detailMessage })


class CompilerTokenCache(
   private val parserCustomizers: List<ParserCustomizer> = emptyList()
) {

   private val streamNameToStream = mutableMapOf<String, CharStream>()
   private val cache: Cache<CharStream, TokenStreamParseResult> = CacheBuilder.newBuilder()
      .build<CharStream, TokenStreamParseResult>()

   fun get(sourceName: String): TokenStreamParseResult? {
      val normalizedSourceName = SourceNames.normalize(sourceName)
      val stream = streamNameToStream[normalizedSourceName] ?: return null
      return cache.getIfPresent(stream)
   }

   fun parse(input: CharStream): TokenStreamParseResult {
      return cache.get(input) {
         val tokenStreamParser =
            parserCustomizers.fold(DefaultTaxiTokenStreamParser() as TaxiTokenStreamParser) { acc, parserCustomizer ->
               parserCustomizer.configure(acc)
            }

         val result = tokenStreamParser.parse(input)

         // Register this stream as the current one for its source name, and evict any
         // previously-registered (now superseded) stream for the same name.  Without this,
         // re-parsing the same source (eg. per keystroke in the language server, which shares
         // one cache instance across compilations) leaks the old entry, and get(sourceName)
         // can return a stale parse.
         val normalizedName = SourceNames.normalize(input.sourceName)
         streamNameToStream.put(normalizedName, input)?.let { previousVersion ->
            if (previousVersion !== input) {
               cache.invalidate(previousVersion)
            }
         }
         result
      }
   }

   /**
    * Visible for testing: the number of parsed streams currently retained in the cache.
    * With invalidation working, re-parsing the same source name repeatedly leaves a single entry.
    */
   internal fun cachedStreamCount(): Long {
      cache.cleanUp()
      return cache.size()
   }
}

data class TokenStreamParseResult(
   val tokens: Tokens, val errors: List<CompilationError>,

   /**
    * Synthetic tokens are things that we created during the
    * compilation process, which weren't present in the original sources.
    *
    * Normally, this is through tooling for things like Autocomplete suggestions,
    * which will attempt to recover from compilation failures by injecting synthetic tokens
    */
   val syntheticTokens: List<Token> = emptyList()
)

data class CompilerConfig(
   @Deprecated("Type checking is now always enabled and cannot be disabled")
   val typeCheckerEnabled: FeatureToggle = FeatureToggle.ENABLED,
   val linterRuleConfiguration: List<LinterRuleConfiguration> = emptyList(),
   val compilerOptions: lang.taxi.packages.CompilerOptions = lang.taxi.packages.CompilerOptions.DEFAULT,

   /**
    * When enabled, the compiler attempts to produce a partial semantic model in the
    * presence of syntax errors, rather than short-circuiting to an empty document.
    *
    * This is intended for tooling (eg., the language server), where returning semantics
    * for the parts of a document that did parse is more useful than returning nothing.
    *
    * Defaults to off, preserving the all-or-nothing behaviour existing consumers rely on.
    */
   val partialCompilationEnabled: Boolean = false
) {
   val linter: Linter by lazy { Linter(linterRuleConfiguration) }
}

/**
 * Extension function to build a CompilerConfig from a TaxiPackageProject.
 *
 * This consolidates configuration from the project's linter settings and compiler options
 * into a single CompilerConfig instance suitable for compilation.
 */
fun TaxiPackageProject.buildCompilerConfig(): CompilerConfig {
   return CompilerConfig(
      typeCheckerEnabled = FeatureToggle.ENABLED,
      linterRuleConfiguration = this.linter.toLinterRules(),
      compilerOptions = this.compilerOptions
   )
}


object ImportSymbolFilters {
   fun excludeNamed(names: Set<ParameterizedName>): ImportSymbolFilter {
      // Excluding nothing is the same as including everything, and lets the compiler re-use
      // the symbols it has already prepared for the documents being imported.
      if (names.isEmpty()) {
         return IncludeEverything
      }
      return { named, _ -> !names.contains(named) }
   }

   /**
    * Excludes symbols that contain sources that come from the specified packages.
    *
    * In the scenario that a symbol contains sources from multiple packages, it will only be excluded
    * if all the declaring packages have been excluded.
    */
   fun excludeByPackageIdentifier(packages: List<PackageIdentifier>): ImportSymbolFilter {
      val excludedPackageNames = packages.map { it.id }
      return { _, compilationUnits ->
         val sourcePackageNames = compilationUnits.mapNotNull { compilationUnit ->

            // Checks to see if the source has had a package identifier prepended
            // in the form of [com.foo/my-project/0.1.0]/someFile.taxi
            // See Orbital's VersionedSource
            val sourceName = compilationUnit.source.sourceName
            if (sourceName.startsWith("[") && sourceName.contains("]/")) {
               sourceName.removePrefix("[").substringBefore("]/")
            } else null
         }

         // It's possible (but not common) that a symbol may exist across multiple sources
         // This is a problem, as effectively we'd have to exclude part of the symbol's declaration, which we can't do.
         // Therefore, we can only exclude symbols where *all* of the packages that make up the symbols sources are excluded.
         sourcePackageNames.none { excludedPackageNames.contains(it) }
      }
   }

   val IncludeEverything: ImportSymbolFilter = { _, _ -> true }
}

/**
 * A predicate which allows excluding certain symbols from imported sources.
 */
typealias ImportSymbolFilter = (ParameterizedName, List<CompilationUnit>) -> Boolean

class Compiler(
   val inputs: List<CharStream>,
   val importSources: List<TaxiDocument> = emptyList(),
   private val tokenCache: CompilerTokenCache = CompilerTokenCache(),
   val config: CompilerConfig = CompilerConfig(),
   val importSymbolFilter: ImportSymbolFilter = ImportSymbolFilters.IncludeEverything
) {
   /**
    * The codes of the compiler's warnings that loading the sources has already reported, by source name
    * (see [TaxiPackageSources.reportedWarnings]). They're left out of the compiler's messages.
    */
   private var reportedWarnings: Map<String, Set<String>> = emptyMap()

   /**
    * Compiles [inputs], leaving out the warnings in [reportedWarnings]: the codes of the compiler's warnings that
    * loading the sources has already reported, by source name (see [TaxiPackageSources.reportedWarnings]).
    */
   constructor(
      inputs: List<CharStream>,
      importSources: List<TaxiDocument>,
      tokenCache: CompilerTokenCache,
      config: CompilerConfig,
      importSymbolFilter: ImportSymbolFilter,
      reportedWarnings: Map<String, Set<String>>
   ) : this(inputs, importSources, tokenCache, config, importSymbolFilter) {
      this.reportedWarnings = reportedWarnings.entries.associate { (sourceName, codes) -> SourceNames.normalize(sourceName) to codes }
   }

   constructor(
      input: CharStream,
      importSources: List<TaxiDocument> = emptyList(),
      config: CompilerConfig = CompilerConfig(),
      importSymbolFilter: ImportSymbolFilter = ImportSymbolFilters.IncludeEverything
   ) : this(listOf(input), importSources, config = config, importSymbolFilter = importSymbolFilter)

   constructor(
      source: String,
      sourceName: String = UNKNOWN_SOURCE,
      importSources: List<TaxiDocument> = emptyList(),
      config: CompilerConfig = CompilerConfig(),
      importSymbolFilter: ImportSymbolFilter = ImportSymbolFilters.IncludeEverything
   ) : this(CharStreams.fromString(source, sourceName), importSources, config = config, importSymbolFilter = importSymbolFilter)

   constructor(
      file: File,
      importSources: List<TaxiDocument> = emptyList(),
      config: CompilerConfig = CompilerConfig(),
      importSymbolFilter: ImportSymbolFilter = ImportSymbolFilters.IncludeEverything
   ) : this(CharStreams.fromPath(file.toPath()), importSources, config = config, importSymbolFilter = importSymbolFilter)

   constructor(
      sources: List<SourceCode>,
      importSources: List<TaxiDocument> = emptyList(),
      config: CompilerConfig = CompilerConfig(),
      importSymbolFilter: ImportSymbolFilter = ImportSymbolFilters.IncludeEverything
   ) : this(sources.map { CharStreams.fromString(it.content, it.sourceName) }, importSources, config = config, importSymbolFilter = importSymbolFilter)

   constructor(
      project: TaxiPackageSources,
      config: CompilerConfig = project.project.buildCompilerConfig(),
      importSources: List<TaxiDocument> = emptyList(),
      importSymbolFilter: ImportSymbolFilter = ImportSymbolFilters.IncludeEverything
   ) : this(
      project.sources.map { CharStreams.fromString(it.content, it.sourceName) },
      importSources,
      CompilerTokenCache(),
      config,
      importSymbolFilter,
      project.reportedWarnings
   ) {
      loadingMessages = project.messages
   }

   /**
    * Problems found loading the sources before they were compiled (see [TaxiPackageSources.messages]).
    * Reported with the compiler's own messages.
    */
   private var loadingMessages: List<CompilationMessage> = emptyList()

   /**
    * The compiler's [messages] that loading hasn't already reported, then the messages from loading.
    */
   private fun withLoadingMessages(messages: List<CompilationError>): List<CompilationError> {
      val notReported = if (reportedWarnings.isEmpty()) messages else messages.filterNot { message ->
         message.severity == Severity.WARNING && message.sourceName != null &&
            message.errorCode in reportedWarnings[SourceNames.normalize(message.sourceName)].orEmpty()
      }
      return notReported + loadingMessages
   }

   init {
      compileBuiltInsOnce()
   }

   companion object {
      /**
       * This is the stdlib, and anything that's
       * defined by BuiltIns.
       * We compile this once, and use this to exclude things like
       * stdlib from duplicate checking.
       *
       * Attempts to do this as a lazy { .. } caused a stack overflow,
       * so using a static atomic reference, and init on construction
       */
      private val builtInCompiledTaxi: AtomicReference<TaxiDocument> = AtomicReference(TaxiDocument.EMPTY)
      private val compilingBuiltIns: java.util.concurrent.atomic.AtomicBoolean =
         java.util.concurrent.atomic.AtomicBoolean(false)


      /**
       * In a thread-safe way, ensures that built-in code is compiled exactly once.
       * Also ensures that we don't try to compile the built-ins when we're currently
       * compiling the built-ins, to avoid recursion
       */
      private fun compileBuiltInsOnce() {
         if (builtInCompiledTaxi.get() === TaxiDocument.EMPTY) {
            if (compilingBuiltIns.compareAndSet(false, true)) {
               try {
                  // Double-check after claiming (someone might have finished between our first check and claiming)
                  if (builtInCompiledTaxi.get() === TaxiDocument.EMPTY) {
                     val compiledBuiltIns = Compiler(BuiltInLibs.builtInSources).compile()
                     builtInCompiledTaxi.set(compiledBuiltIns)
                  }
               } catch (e: Exception) {
                  log().error("Failed to compile internal libraries - this is a fatal error", e)
               } finally {
                  compilingBuiltIns.set(false)
               }
            }
         }
      }


      const val UNKNOWN_SOURCE = "UnknownSource"
      fun forStrings(sources: List<String>) =
         Compiler(sources.mapIndexed { index, source -> CharStreams.fromString(source, "StringSource-$index") })

      fun forFiles(sources: List<File>) =
         Compiler(sources.mapIndexed { index, source -> CharStreams.fromPath(source.toPath()) })

      fun forStrings(vararg source: String) = forStrings(source.toList())

      fun forPackageWithDependencies(
         packageRootPath: Path,
         packageManager: PackageManager? = null
      ): Compiler {

         val thePackageManager = if (packageManager == null) {
            // Only the project's taxi.conf: its sources are loaded below
            val rootProject = TaxiPackageLoader.forDirectoryOrFilePath(packageRootPath).load()
            PackageManager.withDefaultRepositorySystem(
               ImporterConfig.forProject(rootProject)
            )
         } else packageManager
         val sources = TaxiSourcesLoader.loadPackageAndDependencies(packageRootPath, thePackageManager)
         return Compiler(sources)
      }

   }

   private val typeChecker: TypeChecker = TypeChecker(config.typeCheckerEnabled)

   val parseResult: CollectedTokens by lazy {
      collectTokens()
   }

   val tokens: Tokens by lazy {
      parseResult.tokens
   }

   val syntheticTokens: List<Token> by lazy {
      parseResult.syntheticTokens
   }

   private val syntaxErrors: List<CompilationError> by lazy {
      parseResult.errors
   }
   private val tokenProcessorWithImports: TokenProcessor by lazy {
      TokenProcessor(
         tokens,
         importSources + builtInCompiledTaxi.get(),
         typeChecker = typeChecker,
         linter = config.linter,
         importFilter = importSymbolFilter,
         partialCompilationEnabled = config.partialCompilationEnabled
      )
   }
   private val tokenProcessorWithoutImports: TokenProcessor by lazy {
      TokenProcessor(
         tokens,
         collectImports = false,
         typeChecker = typeChecker,
         linter = config.linter,
         importFilter = importSymbolFilter,
         partialCompilationEnabled = config.partialCompilationEnabled
      )
   }

   val typeSystem: TypeSystem
      get() {
         return tokenProcessorWithImports.typeSystem
      }

   fun validate(): List<CompilationError> {
      val compilationErrors = parseResult.errors
      if (compilationErrors.isNotEmpty()) {
         return withLoadingMessages(compilationErrors)
      }
      try {
         val (messages, _) = compileWithMessages()
         return messages
      } catch (e: CompilationException) {
         return e.errors
      }
   }

   /**
    * Returns a list of types declared in this file, including inline type aliases
    * The source is not validated to perform this task, so compilation errors (beyond grammatical errors) are not thrown,
    * and the file may not be valid source.
    */
   fun declaredTypeNames(): List<QualifiedName> {
      return tokenProcessorWithoutImports.findDeclaredTypeNames()
         .filterNot { BuiltInTypes.isBuiltIn(it) }
   }

   fun declaredServiceNames(): List<QualifiedName> {
      return tokenProcessorWithoutImports.findDeclaredServiceNames()
   }

   /**
    * Resolves an unqualified name to its fully qualified name.
    *
    * Pass the [symbolKind] of the thing being looked for - a name is only resolved against
    * symbols of that kind, so looking for a function won't return a type that shares its name.
    */
   fun lookupSymbolByName(
      text: String,
      contextRule: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE
   ): Either<List<CompilationError>, String> {
      return tokenProcessorWithImports.lookupSymbolByName(text, contextRule, symbolKind)
   }

   fun lookupTypeByName(typeType: TaxiParser.TypeReferenceContext): QualifiedName {
      return QualifiedName.from(tokenProcessorWithImports.lookupSymbolByName(typeType))
   }

   fun findInSymbolTree(
      tokenName: String,
      context: ParserRuleContext
   ): Either<List<CompilationError>, List<TextFragmentWithCompiledToken>> {
      return this.tokenProcessorWithImports.findInSymbolTree(tokenName, context)
   }

   fun getDeclarationSource(text: String, context: ParserRuleContext): CompilationUnit? {
      val qualifiedName = tokenProcessorWithImports.lookupSymbolByName(text, context)
         .getOrHandle { errors -> throw CompilationException(errors) }
      return getCompilationUnit(tokenProcessorWithImports, qualifiedName)
   }

   fun getDeclarationSource(name: QualifiedName): CompilationUnit? {
      return getCompilationUnit(tokenProcessorWithImports, name.fullyQualifiedName)
   }

   private fun getCompilationUnit(processor: TokenProcessor, qualifiedName: String): CompilationUnit? {
      val definition = processor.findDefinition(qualifiedName) ?: return null

      // don't return the start of the documentation, as that's not really what
      // was intended
      val startOfDeclaration =
         if (definition.children.any { it::class.java == TaxiParser.TypeDocContext::class.java }) {
            definition.children.filter { it::class.java != TaxiParser.TypeDocContext::class.java }
               .filterIsInstance<ParserRuleContext>()
               .firstOrNull() ?: definition

         } else {
            definition
         }
      return startOfDeclaration.toCompilationUnit()
   }

   fun getDeclarationSource(typeName: TaxiParser.TypeReferenceContext): CompilationUnit? {
      val qualifiedName = tokenProcessorWithImports.lookupSymbolByName(typeName)
      return getCompilationUnit(tokenProcessorWithImports, qualifiedName)
   }

   /**
    * Returns a list of imports declared in this file.
    * The source is not validated to perform this task, so compilation errors (beyond grammatical errors) are not thrown,
    * and the file may not be valid source.
    */
   fun declaredImports(): List<QualifiedName> {
      return tokens.imports.map { (name, _) -> QualifiedName.from(name) }
   }

   fun queries(): List<TaxiQlQuery> {
      val (messages, queries) = queriesWithErrorMessages()
      val errors = messages.filter { it.severity == Severity.ERROR }
      if (errors.isNotEmpty()) {
         throw CompilationException(errors)
      }
      return queries
   }

   fun queriesWithErrorMessages(): Pair<List<CompilationError>, List<TaxiQlQuery>> {
      // In partial-compilation mode we continue with the tokens we do have,
      // rather than short-circuiting to no queries when syntax errors are present.
      if (!config.partialCompilationEnabled && syntaxErrors.isNotEmpty()) {
         return withLoadingMessages(syntaxErrors) to listOf()
      }
      val builder = tokenProcessorWithImports
      val (errors, queries) = builder.buildQueries()
      // In the clean-parse path syntaxErrors is empty here, so this preserves the
      // original behaviour; in partial mode it surfaces the parser's syntax errors too.
      return withLoadingMessages(errors + syntaxErrors) to queries
   }


   fun compileWithMessages(): Pair<List<CompilationError>, TaxiDocument> {
      // Note - leaving this approach for backwards compatiability
      // We could try to continue compiling, with the tokens we do have.
      // In partial-compilation mode we do exactly that, rather than returning an empty document.
      if (!config.partialCompilationEnabled && syntaxErrors.errors().isNotEmpty()) {
         return withLoadingMessages(syntaxErrors) to TaxiDocument.empty()
      }
      val builder = tokenProcessorWithImports
      val (errors, document) = builder.buildTaxiDocument()

      // Combine the errors (from the compiler) and syntaxErrors (from the parser).
      // On the clean-parse path the syntaxErrors are just warnings / info - as actual errors
      // would've prevented compilation.  In partial mode, syntaxErrors retain their original
      // (possibly ERROR) severities.
      return withLoadingMessages(errors + syntaxErrors).filter { it.severity != Severity.DISABLED } to document
   }

   fun compile(): TaxiDocument {
      val (messages, document) = compileWithMessages()
      val errors = messages.filter { it.severity == Severity.ERROR }
      if (errors.isNotEmpty()) {
         throw CompilationException(errors)
      }
      return document
   }

   /**
    * Note that indexes are 0-Based
    */
   fun contextAt(zeroBasedLineIndex: Int, char: Int, sourceName: String = UNKNOWN_SOURCE): ParserRuleContext? {
      val sourceUri = SourceNames.normalize(sourceName)
      if (!tokens.tokenStore.containsTokensForSource(sourceName)) {
         return null
      }
      val tokenTable = tokens.tokenStore.tokenTable(sourceName)

      val closestLineWithContent = searchBackwardsForClosestLine(tokenTable, zeroBasedLineIndex) ?: return null
      val row = tokenTable.row(closestLineWithContent).let {
         if (it.isEmpty()) {
            // This is a workaround.  I've noticed that sometimes the value the compiler
            // contains in it's token table is different than the independent value within the tokenCache.
            // This is clearly a bug, but I can't work out the flow.
            // Instead of fixing the issue, imma just hack around it.  Hackity hackity hackity.
            // There's...like...no chance this'll come back and bite me, right?
            val tokensFromCache = tokenCache.get(sourceName)
            val tokenTableFromCache = tokensFromCache?.tokens?.tokenStore?.tokenTable(sourceName)
            tokenTableFromCache?.row(closestLineWithContent) ?: it
         } else {
            it
         }
      } as SortedMap
      if (row.isEmpty()) {
         return null
      }
      val tokenStartIndices = row.keys as SortedSet
      val nearestStartIndex = tokenStartIndices.takeWhile { startIndex -> startIndex <= char }.lastOrNull()
      val nearestToken = nearestStartIndex?.let { index -> row.get(index) }
         ?.let { ruleContext -> searchWithinTokenChildren(ruleContext, closestLineWithContent, char) }

         ?.let { ruleContext ->
            // If the token we hit was synthetic (ie.,
            // created during the compilation process to recover from errors),
            // then return the token that came before it.
            if (syntheticTokens.contains(ruleContext.start)) {
               ruleContext.parent as ParserRuleContext?
            } else {
               ruleContext
            }
         }



      return nearestToken
   }

   private tailrec fun searchBackwardsForClosestLine(
      tokenTable: Table<RowIndex, ColumnIndex, ParserRuleContext>,
      zeroBasedLineIndex: Int
   ): Int? {
      if (zeroBasedLineIndex < 0) return null
      if (tokenTable.rowKeySet().contains(zeroBasedLineIndex)) {
         return zeroBasedLineIndex
      } else {
         return searchBackwardsForClosestLine(tokenTable, zeroBasedLineIndex - 1)
      }
   }

   private fun searchWithinTokenChildren(
      token: ParserRuleContext,
      zeroBasedLineIndex: Int,
      char: Int
   ): ParserRuleContext {
      val tokens = generateSequence(token.children) { token ->
         val next = token
            .filterIsInstance<ParserRuleContext>()
            .flatMap { it.children ?: emptyList() }
            .filterIsInstance<ParserRuleContext>()
            // Line indexes are 1 based when coming from the compiler
            .filter { (it.start.line - 1) <= zeroBasedLineIndex && it.start.charPositionInLine < char }
         if (next.isNotEmpty()) {
            next
         } else {
            null
         }
      }.toList().flatten()
      return tokens
         .filterIsInstance<ParserRuleContext>()
         .lastOrNull() ?: token
   }


   /**
    * When an exact match isn't possible from location, (ie., because of cmpilation errors),
    * look for the nearest possible context based on the source location.
    */
   fun getNearestToken(line: Int, char: Int, sourceName: String = UNKNOWN_SOURCE): ParseTree? {
      val tokenTable = tokens.tokenStore.tokenTable(sourceName)

      // we can't look up directly from the line number, as some tokens will span multiple lines
      // (especially if there are compiler errors)
      val nearestRow = tokenTable.rowKeySet()
         .takeWhile { rowIndex -> rowIndex <= line }.lastOrNull()
         ?.let { rowIndex -> tokenTable.row(rowIndex) }
         ?: return null

      val nearestTree = nearestRow.values
         .firstOrNull { token -> token.containsLocation(line + 1, char) }
         ?.childAtLocation(line + 1, char)

      return nearestTree
   }

   fun containsTokensForSource(sourceName: String): Boolean {
      return tokens.tokenStore.containsTokensForSource(sourceName)
   }

   data class CollectedTokens(
      val tokens: Tokens,
      val errors: List<CompilationError>,
      val syntheticTokens: List<Token>
   )

   /**
    * Collect the tokens in the input streams found
    * Here, errors will get thrown for syntax issues, but not for
    * semantic issues (eg., invalid types etc).
    *
    * We try to collect as many tokens as possible, to have the richest
    * view of the source.  So, if one stream fails, we'll exclude it and try
    * to parse the rest of the streams.
    * This is to allow tooling (such as VSCode / LSP) to get as much token / type data
    * as possible
    */
   @OptIn(ExperimentalTime::class)
   private fun collectTokens(): CollectedTokens {

//      val builtInSources =
//         BuiltInLibs.builtInLibs.map { CharStreams.fromString(it.sourceCode.content, it.sourceCode.sourceName) }

      val allInputs = inputs //+ builtInSources
      val collectionResult = allInputs.map { input ->
         // We cache the result.
         // This is primarily because the input is a stream, and once parsed the first
         // time, we have to seek back to the start to reparse.
         // This seems wasteful, so we cache.
         // There are other benefits in terms of performance, but these are currently a secondary concern
         tokenCache.parse(input)
      }
      val tokensCollection = collectionResult.map { it.tokens }
      val errors = collectionResult.flatMap { it.errors }
      val syntheticTokens = collectionResult.flatMap { it.syntheticTokens }
      val timedTokens = measureTimedValue {
         Tokens.combine(tokensCollection)
      }

      // Check for duplicate symbol declarations across all named symbols
      val duplicateSeverity = config.compilerOptions.duplicateDefinitionSeverity
      val duplicateErrors =
         timedTokens.value.detectDuplicates(
            duplicateSeverity,
            this.importSources,
            builtInCompiledTaxi.get(),
            importSymbolFilter
         )
      val allErrors = errors + duplicateErrors

      return CollectedTokens(
         timedTokens.value,
         allErrors,
         syntheticTokens,
      )
   }

   fun typeNamesForSource(sourceName: String): List<QualifiedName> {
      return tokens.typeNamesForSource(sourceName)
   }

   fun importTokensInSource(sourceName: String): List<Pair<QualifiedName, TaxiParser.ImportDeclarationContext>> {
      return tokens.importTokensInSource(sourceName)
   }

   fun importedTypesInSource(sourceName: String): List<QualifiedName> {
      return tokens.importedTypeNamesInSource(sourceName)
   }

   fun usedTypedNamesInSource(sourceName: String): Set<QualifiedName> {
      val tokenStore = tokenProcessorWithImports.tokens.tokenStore
      val typeReferences = tokenStore.getTypeReferencesForSourceName(sourceName).flatMap { typeReference ->
         val typeName = try {
            tokenProcessorWithImports.lookupSymbolByName(typeReference)
         } catch (error: CompilationException) {
            null
         }
         listOfNotNull(typeName) + intentOrRelationshipNames(typeReference)
      }
      // Annotations (eg., @HttpOperation) are parsed as a qualifiedName rather than a typeReference,
      // but still resolve through the file's imports, so count them as usages too.
      val annotationReferences = tokenStore.getAnnotationsForSourceName(sourceName).mapNotNull { annotation ->
         val name = annotation.qualifiedName()?.text ?: return@mapNotNull null
         try {
            tokenProcessorWithImports.lookupSymbolByName(name, annotation, SymbolKind.ANNOTATION).getOrNull()
               // An annotation may reference a plain type (eg., @Id against `type Id`), which has been
               // permitted historically - fall back to resolving it as a type
               ?: tokenProcessorWithImports.lookupSymbolByName(name, annotation, SymbolKind.TYPE).getOrNull()
         } catch (error: CompilationException) {
            null
         }
      }
      return (typeReferences + annotationReferences)
         .map { QualifiedName.from(it) }
         .toSet()
   }

   /**
    * Intents and relationships aren't types, but their names are written where a type name would be -
    * eg: `satisfies Purchase`, `call Purchase`, `satisfies worksFor` and `worksFor::LegalEntityName`.
    * Returns the names of any intent or relationship that [typeReference] refers to.
    */
   private fun intentOrRelationshipNames(typeReference: TaxiParser.TypeReferenceContext): List<String> {
      val name = typeReference.qualifiedName()?.text ?: return emptyList()
      return listOf(SymbolKind.INTENT, SymbolKind.RELATIONSHIP).mapNotNull { symbolKind ->
         try {
            tokenProcessorWithImports.lookupSymbolByName(name, typeReference, symbolKind).getOrNull()
               ?.takeIf { qualifiedName -> tokenProcessorWithImports.typeSystem.contains(qualifiedName, symbolKind) }
         } catch (error: CompilationException) {
            null
         }
      }
   }

   /**
    * Compiles the specific expression.
    * It's expected that this is called after a compilation pass (ie.,
    * it's intended for compiler tooling like the Lang server), rather than
    * part of the initial compile process.
    */
   fun compileExpression(expressionGroup: ExpressionGroupContext): Either<List<CompilationError>, out Expression> {
      return tokenProcessorWithImports.expressionCompiler()
         .compile(expressionGroup)
   }
}


internal fun <B> Either<ErrorMessage, B>.toCompilationError(start: Token): Either<CompilationError, B> {
   return this.mapLeft { errorMessage -> errorMessage.toCompilationError(start)!! }
}

internal fun ErrorMessage?.toCompilationError(start: Token): CompilationError? {
   if (this == null) {
      return null
   }
   return CompilationError(start, this)
}

internal fun TaxiParser.OperationSignatureContext.parameters(): List<TaxiParser.OperationParameterContext> {
   return this.operationParameterList()?.operationParameter() ?: emptyList()
}

fun ParserRuleContext.source(): SourceCode {

   val text = if (this.start.startIndex > this.stop.stopIndex) {
      // This shouldn't really happen, unless there's a parse error in the source we were given,
      // However, since we don't have anything to work off, return the whole text
      this.start.inputStream.toString()
   } else {
      this.start.inputStream.getText(Interval(this.start.startIndex, this.stop.stopIndex))
   }
   val origin = this.start.inputStream.sourceName
   return SourceCode(origin, text)
}

fun TaxiParser.LiteralContext.isNullValue(): Boolean {
   return this.text == "null"
}


interface NamespaceQualifiedTypeResolver {
   val namespace: String
   fun resolve(context: TaxiParser.TypeReferenceContext): Either<List<CompilationError>, Type>

   /**
    * Resolves a type name that has been requested in a source file.
    * Considers the namespace it's declared in, and declared imports to qualify
    * short-hand references to fully-qualified imports
    */
   fun resolve(requestedTypeName: String, context: ParserRuleContext): Either<List<CompilationError>, Type>
}


// A chicken out method, where I can't be bothered
// wrapping Either<> call sites to handle the error.
// Just throw the exception.
// In future, we'll be better, promise.
fun Either<List<CompilationError>, Type>.orThrowCompilationException(): Type {
   return this.getOrHandle { e -> throw CompilationException(e) }
}

fun RuleContext.importsInFile(): List<QualifiedName> {
   val topLevel = this.searchUpForRule(
      listOf(
         TaxiParser.SingleNamespaceDocumentContext::class.java,
         TaxiParser.MultiNamespaceDocumentContext::class.java
      )
   )
   if (topLevel == null || topLevel !is ParserRuleContext) {
      return emptyList()
   }
   val imports = topLevel.children.filterIsInstance<TaxiParser.ImportDeclarationContext>()
      .map { QualifiedName.from(it.qualifiedName().identifier().text()) }
   return imports
}

inline fun <reified T : RuleContext, O> RuleContext.ifSearchUpForRuleFindsMatch(expression: (T) -> O?): O? {
   val match = this.searchUpForRule<T>()
   return if (match != null) {
      expression(match)
   } else null
}

inline fun <reified T : RuleContext> ParserRuleContext.hasChildOfType(): Boolean {
   return this.children.filterIsInstance<T>().isNotEmpty()
}

inline fun <reified T : RuleContext> ParserRuleContext.childrenOfType(): List<T> {
   return this.children.filterIsInstance<T>()
}

fun RuleContext.searchUpForRule(ruleType: Class<out RuleContext>): RuleContext? =
   searchUpForRule(listOf(ruleType))

inline fun <reified T : RuleContext> RuleContext.searchUpForRule(): T? =
   searchUpForRule(listOf(T::class.java)) as T?

fun RuleContext.searchUpExcluding(vararg ruleTypes: Class<out RuleContext>): ParserRuleContext? {
   val parent = this.parent ?: return null
   return if (ruleTypes.contains(parent::class.java)) {
      parent.searchUpExcluding(*ruleTypes)
   } else {
      parent as ParserRuleContext
   }
}

/**
 * Finds the nearest rule of one of the given types, by checking this rule,
 * then the rules directly underneath it, then repeating from the parent.
 */
tailrec fun RuleContext.searchUpForRule(ruleTypes: List<Class<out RuleContext>>): RuleContext? {
   if (ruleTypes.containsTypeOf(this)) {
      return this
   }

   for (childIndex in 0 until this.childCount) {
      val child = this.getChild(childIndex)
      if (child is RuleContext && ruleTypes.containsTypeOf(child)) {
         return child
      }
   }

   if (this.parent == null) {
      return null
   }

   return this.parent.searchUpForRule(ruleTypes)

}

/**
 * True if the rule is exactly one of these types.
 * Written as an indexed loop with no iterator, as we walk past a lot of rules
 * while resolving type names.
 */
private fun List<Class<out RuleContext>>.containsTypeOf(rule: RuleContext): Boolean {
   val ruleType = rule.javaClass
   for (index in this.indices) {
      if (this[index] === ruleType) {
         return true
      }
   }
   return false
}

private val namespaceRuleTypes: List<Class<out RuleContext>> = listOf(
   TaxiParser.NamespaceDeclarationContext::class.java,
   TaxiParser.NamespaceBlockContext::class.java,
   TaxiParser.SingleNamespaceDocumentContext::class.java
)

/**
 * The namespace declared by this rule, or by one of the rules directly underneath it.
 * Returns null if neither declares one, which means the namespace comes from further up the tree.
 */
internal fun RuleContext.declaredNamespaceHereOrBelow(): String? {
   val namespaceRule = when {
      namespaceRuleTypes.containsTypeOf(this) -> this
      else -> {
         var match: RuleContext? = null
         for (childIndex in 0 until this.childCount) {
            val child = this.getChild(childIndex)
            if (child is RuleContext && namespaceRuleTypes.containsTypeOf(child)) {
               match = child
               break
            }
         }
         match
      }
   }
   return when (namespaceRule) {
      is TaxiParser.NamespaceDeclarationContext -> namespaceRule.qualifiedName().identifier().text()
      is TaxiParser.NamespaceBlockContext -> namespaceRule.children.filterIsInstance<TaxiParser.QualifiedNameContext>()
         .first().identifier().text()

      is TaxiParser.SingleNamespaceDocumentContext -> namespaceRule.children.filterIsInstance<TaxiParser.NamespaceDeclarationContext>()
         .firstOrNull()?.qualifiedName()?.identifier()?.text()
         ?: Namespaces.DEFAULT_NAMESPACE

      else -> null
   }
}

/**
 * The namespace this rule sits in - the one declared by the closest rule at or above it.
 */
fun RuleContext.findNamespace(): String {
   var rule: RuleContext? = this
   while (rule != null) {
      rule.declaredNamespaceHereOrBelow()?.let { return it }
      rule = rule.parent
   }
   return Namespaces.DEFAULT_NAMESPACE
}

fun TaxiParser.NamespaceDeclarationContext.namespace(): String {
   return this.qualifiedName().identifier().text()
}
