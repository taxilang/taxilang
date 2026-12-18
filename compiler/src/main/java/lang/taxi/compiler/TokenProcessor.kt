package lang.taxi.compiler

import arrow.core.Either
import arrow.core.flatMap
import arrow.core.getOrElse
import arrow.core.handleErrorWith
import arrow.core.left
import arrow.core.right
import lang.taxi.*
import lang.taxi.TaxiParser.*
import lang.taxi.accessors.Argument
import lang.taxi.accessors.ProjectionFunctionScope
import lang.taxi.compiler.annotations.AnnotationTypeBodyContent
import lang.taxi.compiler.collections.CollectionOptionsCompiler
import lang.taxi.compiler.fields.FieldCompiler
import lang.taxi.compiler.fields.FieldTypeSpec
import lang.taxi.compiler.fields.TypeBodyContext
import lang.taxi.compiler.ontology.ConceptCompiler
import lang.taxi.compiler.ontology.IntentCompiler
import lang.taxi.compiler.ontology.OntologyValidator
import lang.taxi.compiler.ontology.RelationshipCompiler
import lang.taxi.compiler.ontology.SatisfiesCompiler
import lang.taxi.compiler.ontology.requireNotConcept
import lang.taxi.expressions.Expression
import lang.taxi.expressions.LiteralArray
import lang.taxi.expressions.LiteralExpression
import lang.taxi.expressions.ObjectLiteralExpression
import lang.taxi.functions.Function
import lang.taxi.linter.Linter
import lang.taxi.messages.Severity
import lang.taxi.ontology.Intent
import lang.taxi.ontology.Relationship
import lang.taxi.ontology.Satisfaction
import lang.taxi.policies.*
import lang.taxi.query.FactValue
import lang.taxi.query.Parameter
import lang.taxi.query.TaxiQlQuery
import lang.taxi.services.*
import lang.taxi.services.operations.constraints.Constraint
import lang.taxi.services.operations.constraints.ExpressionConstraintBuilder
import lang.taxi.services.operations.constraints.OperationConstraintConverter
import lang.taxi.services.operations.constraints.InstanceArgument
import lang.taxi.types.*
import lang.taxi.types.Annotation
import lang.taxi.types.Arrays
import lang.taxi.types.PrimitiveType.Companion.INHERITS_FROM_ANY
import lang.taxi.utils.*
import lang.taxi.values.PrimitiveValues
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.RuleContext
import org.antlr.v4.runtime.tree.TerminalNode
import java.util.IdentityHashMap
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.flatten
import kotlin.collections.set

class TokenProcessor(
   val tokens: Tokens,
   private val importSources: List<TaxiDocument> = emptyList(),
   collectImports: Boolean = true,
   val typeChecker: TypeChecker,
   private val linter: Linter,
   private val importFilter: ImportSymbolFilter,
   /**
    * When enabled, per-declaration compilation is wrapped in a crash guard, and declarations
    * whose names carry ANTLR missing-token markers are skipped, so that a single broken
    * declaration degrades to "this declaration is absent" rather than failing the whole document.
    * See CompilerConfig.partialCompilationEnabled.
    */
   private val partialCompilationEnabled: Boolean = false
) {

   companion object {
      @Deprecated("Unescaping reserved words is handled at the grammar level now, and is not neccessary")
      fun unescape(text: String): String = text.unescaped()

      /**
       * The marker text ANTLR uses for tokens synthesised during inline error recovery
       * (single-token insertion), eg. "<missing IDENTIFIER>".  A declaration whose qualified
       * name contains this is a fragment of mid-edit source and should not enter the document.
       */
      private const val ANTLR_MISSING_TOKEN_MARKER = "<missing"

   }

   constructor(
      tokens: Tokens,
      collectImports: Boolean,
      typeChecker: TypeChecker,
      linter: Linter = Linter.empty()
   ) : this(
      tokens,
      emptyList(),
      collectImports,
      typeChecker,
      linter,
      ImportSymbolFilters.IncludeEverything
   )

   private var createEmptyTypesPerformed: Boolean = false
   val typeSystem: TypeSystem
   private val synonymRegistry: SynonymRegistry<ParserRuleContext>
   private val services = mutableListOf<Service>()
   private val policies = mutableListOf<Policy>()
   private val functions = mutableListOf<Function>()
   private val annotations = mutableListOf<Annotation>()
   private val intents = mutableListOf<Intent>()
   private val relationships = mutableListOf<Relationship>()

   // Created for each compilation, and shared with the compiled TaxiDocument
   private lateinit var satisfaction: Satisfaction

   /**
    * Answers which models satisfy concepts, realise relationships and provide intents.
    * It's created once every type, intent and service has compiled (see [validateOntology]),
    * which is before queries are compiled.
    */
   internal val ontology: Satisfaction
      get() = checkNotNull(ontologyOrNull) { "The ontology is only available once types, intents and services have compiled" }

   /**
    * The [ontology], or null while types, intents and services are still compiling.
    */
   internal val ontologyOrNull: Satisfaction?
      get() = if (::satisfaction.isInitialized) satisfaction else null
   @Deprecated("views are deprecated")
   private val views = mutableListOf<View>()

   val errors = DiagnosticMessageList()

//   private val conditionalFieldSetProcessor = ConditionalFieldSetProcessor(this)
//   private val calculatedFieldSetProcessor = CalculatedFieldSetProcessor(this)

   private val tokensCurrentlyCompiling = mutableSetOf<String>()
   private val queries = mutableListOf<TaxiQlQuery>()
   private val topLevelExpressions = mutableListOf<Expression>()

   /**
    * The namespace each part of the parse tree sits in.
    * Working this out means walking up the tree and looking at everything else declared
    * alongside on the way, and we ask about the same file over and over while compiling it.
    */
   private val namespaceByContext = IdentityHashMap<RuleContext, String>()

   init {
      val importedTokens = if (collectImports) {
         this.errors.addAll(ImportedTypeCollator(tokens, importSources).collectErrors())
         ImportedTokens.forDocuments(importSources, importFilter)
      } else {
         ImportedTokens.NONE
      }

      typeSystem = TypeSystem(importedTokens)
      synonymRegistry = SynonymRegistry(typeSystem)
   }

   fun buildTaxiDocument(): Pair<List<CompilationError>, TaxiDocument> {
      compile()
      val types = typeSystem.typeList(includeImportedTypes = true).toSet()

      // MP: 27-Jan-26: Previously we did not include imported services / functions / policies etc
      // here. This was likely wrong, and broke things when we started fixing duplicate imports.
      // However, this may have knock-on effects (targeted for Taxi 1.71)
      return errors to TaxiDocument(
         types = types,
         services = (importedServices() + services).toSet(),
         policies = (importSources.flatMap { it.policies }.applyImportFiltering() + policies).toSet(),
         functions = (importSources.flatMap { it.functions }.applyImportFiltering() + functions).toSet(),
         annotations = (importSources.flatMap { it.annotations }.applyImportFiltering() + annotations).toSet(),
         views = (importSources.flatMap { it.views }.applyImportFiltering() + views).toSet(),
         queries = (importSources.flatMap { it.queries }.applyImportFiltering() + queries).toSet(),
         expressions = topLevelExpressions.toSet(),
         intents = (importSources.flatMap { it.intents }.applyImportFiltering() + intents).toSet(),
         relationships = allRelationships().toSet(),
         sharedSatisfaction = satisfaction,
      )
   }

   /**
    * Keeps only the imported items the import filter lets through.
    */
   private fun <T: Named> List<T>.applyImportFiltering():List<T> {
      return this.filter { item ->
         require(item is Compiled) { "Expected a Compiled instance, but got ${item::class.simpleName}"}
         importFilter(item.qualifiedName, item.compilationUnits)
      }
   }

   /**
    * The relationships compiled here, plus those from imported documents that the import filter lets through.
    */
   private fun allRelationships(): List<Relationship> =
      (importSources.flatMap { it.relationships }.applyImportFiltering() + relationships).distinctBy { it.qualifiedName }

   /**
    * The services from imported documents that the import filter lets through.
    */
   private fun importedServices(): List<Service> = importSources.flatMap { it.services }.applyImportFiltering()

   fun buildQueries(): Pair<List<CompilationError>, List<TaxiQlQuery>> {
      compile()
      return errors to queries
   }

   // Primarily for language server tooling, rather than
   // compile time - though it should be safe to use in all scnearios
   fun lookupSymbolByName(contextRule: TypeReferenceContext): String {
      createEmptyTypes()
      val namespace = namespaceOf(contextRule)
      return lookupSymbolByName(namespace, contextRule)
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
      createEmptyTypes()
      val namespace = namespaceOf(contextRule)
      return attemptToLookupSymbolByName(namespace, text, contextRule, symbolKind).wrapErrorsInList()
   }

   fun findDeclaredServiceNames(): List<QualifiedName> {
      return tokens.unparsedServices.map { (name, _, _) ->
         QualifiedName.from(name)
      }
   }

   fun findDeclaredTypeNames(): List<QualifiedName> {
      createEmptyTypes()

      // We need to check all the ObjectTypes, to see if they declare any inline type aliases
      val inlineTypeAliases = tokens.unparsedTypes.filter { (_, _, ctx) ->
         ctx is TypeDeclarationContext
      }.flatMap { (_, namespace, ctx) ->
         val typeCtx = ctx as TypeDeclarationContext
         val typeAliasNames = typeCtx.typeBody()?.typeMemberDeclaration()
            ?.filter { memberDeclaration ->
               memberDeclaration.exception == null
                  // When compiling partial sources in the editors, the field declaration can be
                  // null at this point.  It's invalid, but we don't want to throw an NPE
                  && memberDeclaration.fieldDeclaration() != null
            }
            ?.mapNotNull { memberDeclaration ->
               val fieldTypeDeclaration = memberDeclaration.fieldDeclaration().fieldTypeDeclaration()
               when {
                  fieldTypeDeclaration == null -> null
                  fieldTypeDeclaration.inlineInheritedType() != null -> lookupSymbolByName(
                     namespace,
                     memberDeclaration.fieldDeclaration().fieldTypeDeclaration().typeExpression()
                        .nullableTypeReference().typeReference()
                  )

                  else -> null
               }
            } ?: emptyList()
         typeAliasNames.map { QualifiedName.from(it) }
      }

      val declaredTypeNames = typeSystem.typeList().map { it.toQualifiedName() }
      return declaredTypeNames + inlineTypeAliases
   }

   private fun lookupSymbolByName(namespace: Namespace, type: TypeReferenceContext): String {
      return if (PrimitiveType.isPrimitiveType(type.text)) {
         PrimitiveType.fromDeclaration(type.text).qualifiedName
      } else {
         lookupSymbolByName(namespace, type.qualifiedName().text, importsInSource(type))
      }
   }

   internal fun attemptToLookupSymbolByName(
      namespace: Namespace,
      name: String,
      context: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE
   ): Either<CompilationError, String> {
      return try {
         lookupSymbolByName(namespace, name, importsInSource(context), symbolKind).right()
      } catch (e: AmbiguousNameException) {
         CompilationError(context.start, e.message!!, context.source().normalizedSourceName).left()
      }
   }

   // THe whole additionalImports thing is for when we're
   // accessing prior to compiling (ie., in the language server).
   // During normal compilation, don't need to pass anything
   @Deprecated("call attemptToQualify, so errors are caught property")
   private fun lookupSymbolByName(
      namespace: Namespace,
      name: String,
      importsInSource: List<QualifiedName>,
      symbolKind: SymbolKind = SymbolKind.TYPE
   ): String {
      return typeSystem.qualify(namespace, name, importsInSource, symbolKind)

   }

   internal fun getType(
      namespace: Namespace,
      name: String,
      context: ParserRuleContext
   ): Either<List<CompilationError>, Type> {
      return attemptToLookupSymbolByName(namespace, name, context)
         .wrapErrorsInList()
         .flatMap { qfn ->
            try {
               typeSystem.getType(qfn).right()
            } catch (e: UndefinedSymbolException) {
               context.createCompilationError(e.message!!)
            }
         }
   }

   /**
    * Compiles a named token that has not yet been compiled.
    */
   fun <T : Named> compile(named: T, context: ParserRuleContext): Either<List<CompilationError>, T> {
      val namespace = named.toQualifiedName().namespace
      if (tokensCurrentlyCompiling.contains(named.qualifiedName)) {
         // Avoid stack overflows
         // However, the caller may not have a fully implemented token...
         return named.right()
      }

      tokensCurrentlyCompiling.add(named.qualifiedName)
      val result = when {
         named is EnumType -> {
            val token = tokens.unparsedTypesByName[named.qualifiedName]
               ?: return context.createCompilationError("An internal error occurred: Cannot compile requsted token ${named.qualifiedName} as it was not found")
            compileEnum(namespace, named.qualifiedName, token.third as EnumDeclarationContext)
               .map { it as T }
         }

         named is Concept -> {
            val token = tokens.unparsedTypesByName[named.qualifiedName]
               ?: return context.createCompilationError("An internal error occurred: Cannot compile requsted token ${named.qualifiedName} as it was not found")
            ConceptCompiler(this).compileConcept(namespace, named.qualifiedName, token.third as ConceptDeclarationContext)
               .map { it as T }
         }

         named is Type -> {
            val token = tokens.unparsedTypesByName[named.qualifiedName]
               ?: return context.createCompilationError("An internal error occurred: Cannot compile requsted token ${named.qualifiedName} as it was not found")
            compileType(namespace, named.qualifiedName, token.third as TypeDeclarationContext)
               .map { it as T }
         }

         else -> {
            return context.createCompilationError("An internal error occurred: On-demand compilation of token type ${named::class.simpleName} is not implemented")
         }
      }
      tokensCurrentlyCompiling.remove(named.qualifiedName)
      return result
   }

   private fun compile() {
      createEmptyTypes()
      compileTokens()
      compileTypeExtensions()
      compileRelationships()
      // Intents are compiled before services, as operations can refer to the intents they satisfy
      compileIntents()
      compileServices()
      validateOntology()
      // Policies can target services, so must be compiled after them
      compilePolicies()

      compileFunctions()
      applySynonymsToEnums()

      // Queries
      compileQueries()
      compileTopLevelExpressions()
      //
   }

   /**
    * True when [name] carries an ANTLR missing-token marker (only ever true in partial mode).
    * Such names are fragments of mid-edit source and are excluded from the document; the
    * underlying syntax error is already reported by the parser.
    */
   private fun hasMissingTokenMarker(name: String): Boolean {
      return partialCompilationEnabled && name.contains(ANTLR_MISSING_TOKEN_MARKER)
   }

   private fun declarationCompilationError(
      context: ParserRuleContext,
      declarationName: String,
      throwable: Throwable
   ): CompilationError {
      return CompilationError(
         context.toCompilationUnit(),
         "Declaration '$declarationName' could not be compiled: ${throwable.message ?: throwable::class.simpleName}",
         throwable = throwable
      )
   }

   /**
    * Runs [block]. In partial-compilation mode, an unexpected exception thrown while compiling the
    * declaration is recorded as a CompilationError against [context] and compilation continues with
    * the next declaration; otherwise (partial mode off) the exception propagates unchanged.
    *
    * Catches Throwable, not Exception: mid-edit sources can reach unfinished compiler paths that
    * throw NotImplementedError (an Error). VirtualMachineErrors are rethrown.
    */
   private fun runCatchingDeclarationErrors(context: ParserRuleContext, declarationName: String, block: () -> Unit) {
      if (!partialCompilationEnabled) {
         block()
         return
      }
      try {
         block()
      } catch (e: Throwable) {
         if (e is VirtualMachineError) throw e
         errors.add(declarationCompilationError(context, declarationName, e))
      }
   }

   /**
    * As [runCatchingDeclarationErrors], for phases whose per-declaration step yields an Either. In
    * partial mode a caught exception is returned as a Left CompilationError so it flows through the
    * existing error-collection machinery; otherwise it propagates unchanged.
    */
   private fun <T> runCatchingDeclarationErrorsEither(
      context: ParserRuleContext,
      declarationName: String,
      block: () -> Either<List<CompilationError>, T>
   ): Either<List<CompilationError>, T> {
      if (!partialCompilationEnabled) {
         return block()
      }
      return try {
         block()
      } catch (e: Throwable) {
         if (e is VirtualMachineError) throw e
         listOf(declarationCompilationError(context, declarationName, e)).left()
      }
   }

   /**
    * As [runCatchingDeclarationErrors], for the type-extension phase whose per-declaration step
    * yields a nullable CompilationError. In partial mode a caught exception is returned as that
    * CompilationError; otherwise it propagates unchanged.
    */
   private fun runCatchingExtensionErrors(context: ParserRuleContext, block: () -> CompilationError?): CompilationError? {
      if (!partialCompilationEnabled) {
         return block()
      }
      return try {
         block()
      } catch (e: Throwable) {
         if (e is VirtualMachineError) throw e
         declarationCompilationError(context, "type extension", e)
      }
   }

   private fun compileTopLevelExpressions() {
      this.tokens.topLevelExpressions.forEach { expression ->
         runCatchingDeclarationErrors(expression, "expression") {
            expressionCompiler(null)
               .compile(expression)
               .collectErrors(errors)
               .map { topLevelExpressions.add(it) }
         }
      }
   }

   private fun compileQueries() {
      this.tokens.anonymousQueries.forEach { (namespace, anonymousQueryContex) ->
         runCatchingDeclarationErrors(anonymousQueryContex, "anonymous query") {
            val queryName = QualifiedName(namespace, NameGenerator.generate("AnonymousQuery"))
            QueryCompiler(this, expressionCompiler())
               .parseQueryBody(
                  name = queryName,
                  parameters = emptyList(),
                  annotations = collateAnnotations(anonymousQueryContex.queryBody().annotation()),
                  docs = null,
                  ctx = anonymousQueryContex.queryBody(),
                  compilationUnit = anonymousQueryContex.toCompilationUnit(includeImportsPresentInFile = true)
               )
               .mapLeft { compilationErrors -> errors.addAll(compilationErrors) }
               .map { taxiQlQuery ->
                  queries.add(taxiQlQuery)
               }
         }
      }

      this.tokens.namedQueries
         .filterNot { (qualifiedName, _, _) -> hasMissingTokenMarker(qualifiedName) }
         .forEach { (qualifiedName, namespace, namedQueryContext) ->
            runCatchingDeclarationErrors(namedQueryContext, qualifiedName) {
               val queryQualifiedName = QualifiedName.from(qualifiedName)
               val annotations = collateAnnotations(namedQueryContext.annotation())
               val docs = parseTypeDoc(namedQueryContext.typeDoc())
               val parametersOrErrors =
                  namedQueryContext.queryName().queryParameters()?.queryParamList()?.queryParam()
                     ?.mapIndexed { idx, queryParam ->
                        val annotations = collateAnnotations(queryParam.annotation())
                        val parameterName = queryParam.identifier().text ?: "p$idx"
                        val queryParameter: Either<List<CompilationError>, Parameter> =
                           typeOrError(namespaceOf(namedQueryContext), queryParam.nullableTypeReference().typeReference())
                              .flatMap { requireNotConcept(it, queryParam, "a query parameter type") }
                              .map { parameterType ->
                                 val isNullable = queryParam.nullableTypeReference().Nullable() != null
                                 Parameter(parameterName, FactValue.Variable(parameterType, parameterName), annotations, isNullable)
                              }
                        queryParameter
                     }?.invertEitherList() ?: emptyList<Parameter>().right()
               parametersOrErrors
                  .mapLeft { compilationErrors -> errors.addAll(compilationErrors.flatten()) }
                  .map { parameters ->
                     QueryCompiler(this, expressionCompiler())
                        .parseQueryBody(
                           name = queryQualifiedName,
                           parameters = parameters,
                           annotations = annotations,
                           docs = docs,
                           ctx = namedQueryContext.queryBody(),
                           compilationUnit = namedQueryContext.toCompilationUnit(includeImportsPresentInFile = true)
                        )
                        .mapLeft { compilationErrors -> errors.addAll(compilationErrors) }
                        .map { taxiQlQuery -> queries.add(taxiQlQuery) }
                  }
            }
         }
   }

   private fun applySynonymsToEnums() {
      // Now we have a full picture of all the enums, we can
      // map the synonyms effectively
      val typesWithSynonyms = synonymRegistry.getTypesWithSynonymsRegistered()
      typesWithSynonyms.keys
         .flatMap { typeName -> typeSystem.tokensWithName(typeName.fullyQualifiedName) }
         .filterIsInstance<EnumType>()
         .map { enum ->
            val valueExtensions = typesWithSynonyms.getValue(enum.toQualifiedName()).flatMap { enumValueQualifiedName ->
               val (_, enumValueName) = Enums.splitEnumValueQualifiedName(enumValueQualifiedName)
               val valueExtensions = synonymRegistry.synonymsFor(enumValueQualifiedName)
                  .distinctBy { it.first }
                  .filter { (_, parserContext) -> registerErrorsForInvalidSynonyms(enum, enumValueName, parserContext) }
                  .filter { (synonymEnumValue, _) ->
                     synonymEnumValue != enumValueQualifiedName &&// Don't allow synonyms to ourselves
                        enum.ofName(enumValueName).synonyms.none { it == synonymEnumValue } // Ignore synonyms that are already present
                  }
                  .map { (synonym, context) ->
                     EnumValueExtension(
                        enumValueName,
                        emptyList(),
                        listOf(synonym),
                        compilationUnit = context.toCompilationUnit()
                     )
                  }
               valueExtensions
            }
            if (valueExtensions.isNotEmpty()) {
               // Bit of a hack here on the compilationUnit.  Not sure what to use
               valueExtensions
                  .forEach {
                     enum.addExtension(EnumExtension(listOf(it), compilationUnit = it.compilationUnit))
                  }
            }
         }

   }

   private fun registerErrorsForInvalidSynonyms(
      enum: EnumType,
      enumValueName: String,
      parserContext: ParserRuleContext
   ): Boolean {
      return if (!enum.hasName(enumValueName)) {
         errors.add(
            CompilationError(
               parserContext.start,
               "$enumValueName is not defined on type ${enum.qualifiedName}"
            )
         )
         false
      } else {
         true
      }
   }

   fun findDefinition(qualifiedName: String): ParserRuleContext? {
      createEmptyTypes()
      val definitions = this.tokens.unparsedTypes.filter { (name, _, _) -> name == qualifiedName }
      return when {
         definitions.isEmpty() -> null
         definitions.size == 1 -> definitions.first().third
         else -> {
            error("Found multiple definitions for $qualifiedName - this shouldn't happen")
         }
      }
   }

   private fun createEmptyTypes() {
      if (createEmptyTypesPerformed) {
         return
      }
      tokens.unparsedFunctions
         .filterNot { (tokenName, _, _) -> hasMissingTokenMarker(tokenName) }
         .forEach { (tokenName, _, token) ->
         typeSystem.register(Function.undefined(tokenName))
      }
      tokens.unparsedIntents
         .filterNot { (tokenName, _, _) -> hasMissingTokenMarker(tokenName) }
         .forEach { (tokenName, _, _) -> typeSystem.register(Intent.undefined(tokenName)) }
      tokens.unparsedRelationships
         .filterNot { (tokenName, _, _) -> hasMissingTokenMarker(tokenName) }
         .forEach { (tokenName, _, _) -> typeSystem.register(Relationship.undefined(tokenName)) }
      tokens.unparsedTypes
         .filterNot { (tokenName, _, _) -> hasMissingTokenMarker(tokenName) }
         .forEach { (tokenName, _, token) ->
         when (token) {
            is AnnotationTypeDeclarationContext -> typeSystem.register(AnnotationType.undefined(tokenName))
            is EnumDeclarationContext -> typeSystem.register(EnumType.undefined(tokenName))
            is TypeDeclarationContext -> typeSystem.register(ObjectType.undefined(tokenName))
            is TypeAliasDeclarationContext -> typeSystem.register(TypeAlias.undefined(tokenName))
            is ConceptDeclarationContext -> typeSystem.register(Concept.undefined(tokenName))
         }
      }
      val serviceDefinitions = tokens.unparsedServices
         .filterNot { (qualifiedName, _, _) -> hasMissingTokenMarker(qualifiedName) }
         .map { (qualifiedName, _, context) ->
         val serviceBody = context.serviceBody()
         val operations = serviceBody?.serviceBodyMember()
            ?.mapNotNull { it.serviceOperationDeclaration() }
            ?.map { operationDeclaration -> operationDeclaration.operationSignature().identifier().text }
            ?: emptyList()
         ServiceDefinition(qualifiedName, operations)
      }
      typeSystem.registerServiceDefinitions(serviceDefinitions)
      createEmptyTypesPerformed = true
   }

   private fun compileTokens() {
      val enumUnparsedTypes = tokens
         .unparsedTypes
         .filter { (_, _, context) -> context is EnumDeclarationContext }

      val nonEnumParsedTypes = tokens
         .unparsedTypes
         .filter { (_, _, context) -> context !is EnumDeclarationContext }

      enumUnparsedTypes
         .plus(nonEnumParsedTypes)
         .filterNot { (tokenName, _, _) -> hasMissingTokenMarker(tokenName) }
         .forEach { (tokenName, _, token) ->
            runCatchingDeclarationErrors(token, tokenName) {
               compileToken(tokenName, token)
            }
         }
   }

   private fun compileToken(tokenName: String, token: ParserRuleContext) {
      val inlineTypeEntry = tokens.unparsedInlineTypesByName[tokenName]
      if (inlineTypeEntry != null) {
         // The requested type is defined inline.
         // Rather than compile the requested type, compile the type that declares it.
         val inlineTypeDeclarationType = inlineTypeEntry.second
         if (inlineTypeDeclarationType == tokenName) {
            errors.add(
               CompilationError(
                  token.toCompilationUnit(),
                  "Type $tokenName is redeclared within it's own type. This is invalid"
               )
            )
            return
         }
         compileToken(inlineTypeDeclarationType, token)
         return
      }
      val (_, namespace, tokenRule) = tokens.unparsedTypesByName[tokenName]!!
      if (typeSystem.isDefined(tokenName) && typeSystem.getType(tokenName) is TypeAlias) {
         // As type aliases can be defined inline, it's perfectly acceptable for
         // this to already exist
         return
      }

      if (tokensCurrentlyCompiling.contains(tokenName)) {
         return
      }

      tokensCurrentlyCompiling.add(tokenName)
      try {
         when (tokenRule) {
            is TypeDeclarationContext -> compileType(namespace, tokenName, tokenRule).collectErrors(errors)
            is AnnotationTypeDeclarationContext -> compileAnnotationType(
               tokenName,
               namespace,
               tokenRule
            ).collectErrors(errors)

            is EnumDeclarationContext -> compileEnum(namespace, tokenName, tokenRule).collectErrors(errors)
            is TypeAliasDeclarationContext -> compileTypeAlias(
               namespace,
               tokenName,
               tokenRule
            ).collectErrors(errors)

            is PartialModelDeclarationContext -> compilePartialModel(tokenName, tokenRule).collectErrors(errors)
            is ConceptDeclarationContext -> ConceptCompiler(this).compileConcept(namespace, tokenName, tokenRule)
               .collectErrors(errors)

            else -> TODO("Not handled: $tokenRule")
         }.map { type ->
            this.errors.addAll(linter.lint(type))
            type
         }
      } finally {
         tokensCurrentlyCompiling.remove(tokenName)
      }
   }

   private fun applyLinterRules(type: Type): Collection<CompilationError> {
      TODO("Not yet implemented")
   }

   private fun compileTypeExtensions() {
      val errors = tokens.unparsedExtensions.mapNotNull { (namespace, typeRule) ->
         runCatchingExtensionErrors(typeRule) {
            when (typeRule) {
               is TypeExtensionDeclarationContext -> compileTypeExtension(namespace, typeRule)
               is TypeAliasExtensionDeclarationContext -> compileTypeAliasExtension(namespace, typeRule)
               is EnumExtensionDeclarationContext -> compileEnumExtension(namespace, typeRule)
               else -> TODO("Not handled: $typeRule")
            }
         }
      }
      this.errors.addAll(errors)

   }

   private fun compileTypeAliasExtension(
      namespace: Namespace,
      typeRule: TypeAliasExtensionDeclarationContext
   ): CompilationError? {
      return attemptToLookupSymbolByName(namespace, typeRule.identifier().text, typeRule).flatMap { typeName ->
         val type = typeSystem.getType(typeName) as TypeAlias
         val annotations = collateAnnotations(typeRule.annotation())
         val typeDoc = parseTypeDoc(typeRule.typeDoc())
         type.addExtension(TypeAliasExtension(annotations, typeRule.toCompilationUnit(), typeDoc))
            .mapLeft { it.toCompilationError(typeRule.start) }
      }.errorOrNull()
   }

   private fun compileTypeExtension(
      namespace: Namespace,
      typeRule: TypeExtensionDeclarationContext
   ): CompilationError? {
      val typeName =
         when (val typeNameEither = attemptToLookupSymbolByName(namespace, typeRule.identifier().text, typeRule)) {
            is Either.Left -> return typeNameEither.value // return the compilation error now and stop
            is Either.Right -> typeNameEither.value
         }
      val type = typeSystem.getType(typeName)

      return when (type) {
         is ObjectType -> compileObjectTypeExtension(namespace, typeName, type, typeRule)
         is Concept -> Errors.withCode(
            ErrorCodes.CONCEPT_NOT_EXTENSIBLE,
            "${type.toQualifiedName().shortDisplayName} is a concept, and concepts can't be extended. Declare a new concept that inherits from ${type.toQualifiedName().shortDisplayName} instead",
            typeRule.toCompilationUnit()
         )
         else -> CompilationError(
            typeRule.toCompilationUnit(),
            "Defining type extensions for token type ${type::class.simpleName} is not supported"
         )
      }

   }


   private fun compileObjectTypeExtension(
      namespace: Namespace,
      typeName: String,
      type: ObjectType,
      typeRule: TypeExtensionDeclarationContext
   ): CompilationError? {
      val annotations = collateAnnotations(typeRule.annotation())
      val typeDoc = parseTypeDoc(typeRule.typeDoc()?.source()?.content)
      val fieldExtensions = typeRule.typeExtensionBody().typeExtensionMemberDeclaration().map { member ->
         val fieldName = member.typeExtensionFieldDeclaration().identifier().text
         val fieldAnnotations = collateAnnotations(member.annotation())
         val refinedType =
            member.typeExtensionFieldDeclaration()?.typeExtensionFieldTypeRefinement()?.typeReference()?.let {
               val refinedType = typeSystem.getType(lookupSymbolByName(namespace, it.text, importsInSource(it)))
               assertTypesCompatible(type.field(fieldName).type, refinedType, fieldName, typeName, typeRule)
            }

//         val enumConstantValue = member
//            ?.typeExtensionFieldDeclaration()
//            ?.typeExtensionFieldTypeRefinement()
//            ?.constantDeclaration()
//            ?.defaultDefinition()
//            ?.qualifiedName()?.let { enumDefaultValue ->
//               assertEnumDefaultValueCompatibility(
//                  refinedType!! as EnumType,
//                  enumDefaultValue.text,
//                  fieldName,
//                  typeRule
//               )
//            }

//         val constantValue = enumConstantValue ?: member
//            ?.typeExtensionFieldDeclaration()
//            ?.typeExtensionFieldTypeRefinement()
//            ?.constantDeclaration()
//            ?.defaultDefinition()
//            ?.let { defaultDefinitionContext ->
//               defaultValueParser.parseDefaultValue(defaultDefinitionContext, refinedType!!)
//            }?.collectError(errors)?.getOrElse { null }

         // Read @Format here, as inline fields do in FieldCompiler, so the extension's format takes effect (ORBI-109)
         val fieldType = refinedType ?: if (type.hasField(fieldName)) type.field(fieldName).type else null
         val fieldFormat = fieldType?.let {
            parseTypeFormat(fieldAnnotations, fieldType, member).getOrElse { formatErrors ->
               this.errors.addAll(formatErrors)
               null
            }
         }

         FieldExtension(fieldName, fieldAnnotations, refinedType, null, fieldFormat)
      }
      val errorMessage =
         type.addExtension(ObjectTypeExtension(annotations, fieldExtensions, typeDoc, typeRule.toCompilationUnit()))
      return errorMessage
         .mapLeft { it.toCompilationError(typeRule.start) }
         .errorOrNull()
   }

   private fun assertTypesCompatible(
      originalType: Type,
      refinedType: Type,
      fieldName: String,
      typeName: String,
      typeRule: TypeExtensionDeclarationContext
   ): Type {
      if (!refinedType.isAssignableTo(originalType)) {
         throw CompilationException(
            typeRule.start,
            "Cannot refine field '$fieldName' on $typeName to ${refinedType.qualifiedName} as it is incompatible with the existing type of ${originalType.qualifiedName}",
            typeRule.source().sourceName
         )
      }
      return refinedType
   }

   private fun assertLiteralDefaultValue(
      refinedType: Type,
      defaultValue: Any,
      fieldName: String,
      typeRule: TypeExtensionDeclarationContext
   ) {
      val valid = when {
         refinedType.basePrimitive == PrimitiveType.STRING && defaultValue is String -> true
         refinedType.basePrimitive == PrimitiveType.DECIMAL && defaultValue is Number -> true
         refinedType.basePrimitive == PrimitiveType.INTEGER && defaultValue is Number -> true
         refinedType.basePrimitive == PrimitiveType.BOOLEAN && defaultValue is Boolean -> true
         else -> false
      }
      if (!valid) {
         throw CompilationException(
            typeRule.start,
            "Cannot set default value for field $fieldName as $defaultValue as it is not compatible with ${refinedType.basePrimitive?.qualifiedName}",
            typeRule.source().sourceName
         )
      }
   }

   private fun assertEnumDefaultValueCompatibility(
      enumType: EnumType,
      defaultValue: String,
      fieldName: String,
      typeRule: TypeExtensionDeclarationContext
   ): EnumValue {
      return enumType.values.firstOrNull { enumValue -> enumValue.enumValueQualifiedName == defaultValue }
         ?: throw CompilationException(
            typeRule.start,
            "Cannot set default value for field $fieldName as $defaultValue as enum ${enumType.toQualifiedName().fullyQualifiedName} does not have corresponding value",
            typeRule.source().sourceName
         )
   }

   private fun compileTypeAlias(
      namespace: Namespace,
      tokenName: String,
      tokenRule: TypeAliasDeclarationContext
   ): Either<List<CompilationError>, TypeAlias> {
      return parseType(namespace, tokenRule.aliasedType().typeReference()).map { aliasedType ->
         val annotations = collateAnnotations(tokenRule.annotation())
         val definition = TypeAliasDefinition(
            aliasedType,
            annotations,
            tokenRule.toCompilationUnit(),
            typeDoc = parseTypeDoc(tokenRule.typeDoc())
         )
         val typeAlias = TypeAlias(tokenName, definition)
         this.typeSystem.register(typeAlias)
         typeAlias
      }
   }

   fun List<TerminalNode>.text(): String {
      return this.joinToString(".")
   }

   private fun compileAnnotationType(
      name: String,
      namespace: Namespace,
      token: AnnotationTypeDeclarationContext
   ): Either<List<CompilationError>, AnnotationType> {
      val typeWithFields = AnnotationTypeBodyContent(token.annotationTypeBody(), namespace)
      val fieldCompiler = FieldCompiler(
         this,
         typeWithFields,
         name,
         this.errors
      )
      val fieldsOrErrors = fieldCompiler
         .compileAllFields()
         .right()
//         .map { field ->
//            if (Arrays.unwrapPossibleArrayType(field.type).isScalar || field.type is AnnotationType) {
//               // Validate that annotation fields use primitive types, primitive arrays or another Annotation Type.
//               field.right()
//
//            } else {
//               CompilationError(
//                  token.start,
//                  "Field ${field.name} declares an invalid type (${field.type.qualifiedName}). Only Strings, Numbers, Booleans or Enums are supported for annotation properties"
//               ).left()
//
//            }
//         }.invertEitherList()

      // Parse inheritance
      val declaredInheritance = parseAnnotationTypeInheritance(namespace, token.listOfInheritedTypes())
      val inheritanceErrors = validateAnnotationInheritance(name, token, declaredInheritance)

      if (inheritanceErrors.isNotEmpty()) {
         return inheritanceErrors.left()
      }

      return fieldsOrErrors.map { fields ->
         val annotations = collateAnnotations(token.annotation())
         val typeDoc = parseTypeDoc(token.typeDoc())
         val definition = AnnotationTypeDefinition(
            fields,
            annotations,
            declaredInheritance,
            typeDoc,
            token.toCompilationUnit()
         )
         typeSystem.register(
            AnnotationType(
               name,
               definition
            )
         )
      }

   }

   private fun parseAnnotationTypeInheritance(
      namespace: Namespace,
      listOfInheritedTypes: ListOfInheritedTypesContext?
   ): List<Type> {
      if (listOfInheritedTypes == null) return emptyList()
      return listOfInheritedTypes.typeReference().mapNotNull { typeTypeContext ->
         parseInheritedType(namespace, typeTypeContext) { it.right() }
      }.distinct()
   }

   private fun validateAnnotationInheritance(
      annotationName: String,
      token: AnnotationTypeDeclarationContext,
      inheritedTypes: List<Type>
   ): List<CompilationError> {
      val errors = mutableListOf<CompilationError>()

      // Check that all inherited types are annotations
      inheritedTypes.forEach { inheritedType ->
         if (inheritedType !is AnnotationType) {
            errors.add(
               CompilationError(
                  token.start,
                  "$annotationName cannot inherits from ${inheritedType.qualifiedName} as ${inheritedType.qualifiedName} is not an annotation",
                  token.source().normalizedSourceName
               )
            )
         }
      }

      // Check for circular inheritance (similar to checkForCircularTypeInheritance)
      inheritedTypes.forEach { inheritedType ->
         if (inheritedType.allInheritedTypes.any { it.toQualifiedName().parameterizedName == annotationName }) {
            errors.add(
               CompilationError(
                  token.start,
                  "$annotationName contains a loop in its inheritance chain",
                  token.source().normalizedSourceName
               )
            )
         }
      }

      return errors
   }

   private fun compilePartialModel(tokenName: String, tokenRule: PartialModelDeclarationContext): Either<List<CompilationError>, ObjectType> {
      return PartialModelCompiler(this)
         .compilePartialModel(QualifiedName.from(tokenName), tokenRule)
   }

   private fun compileType(
      namespace: Namespace,
      typeName: String,
      ctx: TypeDeclarationContext,
      activeScopes: List<ProjectionFunctionScope> = emptyList()
   ): Either<List<CompilationError>, ObjectType> {
      val typeKind = TypeKind.fromSymbol(ctx.typeKind().text)
      if (ctx.typeBody()?.spreadOperatorDeclaration() != null) {
         return listOf(
            CompilationError(
               ctx.start,
               "Spread operator is not allowed for model definitions. Found in model ${ctx.typeBody()?.text}",
               ctx.source().normalizedSourceName
            )
         )
            .left()
      }
      val fields = ctx.typeBody()?.let { typeBody ->
         val typeBodyContext = TypeBodyContext(typeBody, namespace)
         FieldCompiler(this, typeBodyContext, typeName, this.errors)
            .compileAllFields()
      } ?: emptyList()

      val annotations = collateAnnotations(ctx.annotation())
      val modifiers = parseModifiers(ctx.typeModifier())
      val declaredInheritence = parseTypeInheritance(namespace, ctx.listOfInheritedTypes())

      val interimDefinition = ObjectTypeDefinition(
         fields = fields.toSet(),
         annotations = annotations.toSet(),
         modifiers = modifiers,
         inheritsFrom = declaredInheritence,
         formatAndOffset = null,
         typeDoc = "This type is currently under construction",
         typeKind = typeKind,
         expression = null, // We'll parse the expression in a bit...
         compilationUnit = ctx.toCompilationUnit(),
         definitionUnderConstruction = true
      )
      val interimType = ObjectType(
         typeName, interimDefinition
      )
      // Before we can parse the expression, we need to register an interim version of this type,
      // to handle things like circular references within the expression.
      // TODO : Passing overwrite here, as otherwsie we're getting redefinition exceptions.
      // However, that shouldn't happen, as this should be the first time we register a type.
      // Need to investigate.
      if (!this.typeSystem.isDefined(typeName)) {
         this.typeSystem.register(interimType)
      }


      val expression = ctx.expressionTypeDeclaration()?.let {
         parseTypeExpression(it.expressionGroup(), activeScopes, interimType)
      }?.getOrElse { errors ->
         return errors.left()
      }

      val inherits = declaredInheritence.let { explicitInheritence ->
         // If we have an expression, then the return type is inferrable from that
         if (explicitInheritence == INHERITS_FROM_ANY && expression != null && expression.returnType != interimType) {
            listOf(expression.returnType)
         } else {
            explicitInheritence
         }
      }

      checkForCircularTypeInheritance(typeName, ctx, inherits)?.let { compilationError ->
         return listOf(compilationError).left()
      }

      val typeDoc = parseTypeDoc(ctx.typeDoc()?.source()?.content)
      val dependantTypeNames = fields.map { it.type.toQualifiedName() } +
         annotations.mapNotNull { it.type?.toQualifiedName() } +
         inherits
            // Exclude imports of formatted types.
            // This happens in cases like:
            // import lang.taxi.FormattedInstant_428af4 <-- We want to exclude this import, it's not useful
            // type FooDate inherits Instant( @format = 'mm/dd/yyThh:nn:ss.mmmmZ' )
            .filterNot { it.declaresFormat && it.toQualifiedName().typeName.startsWith("Formatted") }
            .map { it.toQualifiedName() }


      val definition = ObjectTypeDefinition(
         fields = fields.toSet(),
         annotations = annotations.toSet(),
         modifiers = modifiers,
         inheritsFrom = inherits,
         formatAndOffset = null,
         typeDoc = typeDoc,
         typeKind = typeKind,
         expression = expression,
         compilationUnit = ctx.toCompilationUnit(dependantTypeNames),
         satisfies = SatisfiesCompiler(this).compileModelSatisfies(typeName, typeKind, ctx.satisfiesClause())
      )
      val type = ObjectType(
         typeName, definition
      ).let { typeWithoutFormat ->
         val format = parseTypeFormat(annotations, typeWithoutFormat, ctx)
            .getOrElse {
               this.errors.addAll(it)
               null
            }
         ObjectType(
            typeName,
            definition.copy(formatAndOffset = format)
         )
      }

      // Now that the type is fully constructed, we need to make sure that any expressions
      // that were defined are actually assignable.
      // Prevously this wasn't possible, as the type was under construction
      if (type.expression != null) {
         val expressionError = typeChecker.assertIsAssignable(type.expression!!.returnType, type, ctx.expressionTypeDeclaration())
         if (expressionError != null) {
            return listOf(expressionError).left()
         }
      }

      return this.typeSystem.register(
         type, overwrite = true
      ).right()
   }

   fun expressionCompiler(
      fieldCompiler: FieldCompiler? = null,
      scopedArguments: List<Argument> = emptyList()
   ): ExpressionCompiler {
      return ExpressionCompiler(this, typeChecker, errors, fieldCompiler, scopedArguments)
   }

   private fun parseTypeExpression(
      expressionGroup: ExpressionGroupContext,
      activeScopes: List<ProjectionFunctionScope>,
      assignmentType: ObjectType
   ): Either<List<CompilationError>, Expression> {
      return expressionCompiler(scopedArguments = activeScopes).compile(expressionGroup, targetType = assignmentType)
         .flatMap { expression ->
            if (Arrays.isArray(expression.returnType)) {
               listOf(
                  CompilationError(
                     expressionGroup.toCompilationUnit(),
                     "Expression types may not return arrays. Use a function instead"
                  )
               )
                  .left()
            } else {
               expression.right()

            }
         }
   }

   internal fun checkForCircularTypeInheritance(
      typeName: String,
      ctx: ParserRuleContext,
      inherits: List<Type>,
      detectedTypeNames: MutableSet<String> = mutableSetOf()
   ): CompilationError? {
      if (inherits.isEmpty()) {
         return null
      }
      // Does this directly inherit from itself?
      if (inherits.any { it.toQualifiedName().parameterizedName == typeName }) {
         return CompilationError(
            ctx.toCompilationUnit(),
            "$typeName cannot inherit from itself"
         )
      }


      // Is there a loop somewhere?
      val typesWithInheritenceLoops =
         inherits.filter { it.allInheritedTypes.any { it.toQualifiedName().parameterizedName == typeName } }
      if (typesWithInheritenceLoops.isNotEmpty()) {
         return CompilationError(
            ctx.toCompilationUnit(),
            "$typeName contains a loop in it's inheritance.  Check the inheritance of the following types: ${
               typesWithInheritenceLoops.filter { it.toQualifiedName().parameterizedName != typeName }
                  .joinToString { it.toQualifiedName().parameterizedName }
            }"
         )
      }

      return null
   }

   private fun compileAnonymousType(
      namespace: Namespace,
      typeName: String,
      anonymousTypeDefinition: AnonymousTypeDefinitionContext,
      resolutionContext: ResolutionContext,
   ): Either<List<CompilationError>, Type> {
      val annotations = collateAnnotations(anonymousTypeDefinition.annotation())
      val (fields, expression) = anonymousTypeDefinition.typeBody().let { typeBody ->
         val typeBodyFieldDeclarationParent =
            typeBody.parent?.searchUpForRule(FieldDeclarationContext::class.java) as? FieldDeclarationContext
         val typeBodyFieldObjectType =
            typeBodyFieldDeclarationParent?.fieldTypeDeclaration()?.typeExpression()?.nullableTypeReference()
               ?.typeReference()?.let {
                  parseType(namespace, it).getOrNull() as? ObjectType
               }
         val typeBodyContext = TypeBodyContext(typeBody, namespace, typeBodyFieldObjectType)
         val fieldCompiler = FieldCompiler(this, typeBodyContext, typeName, errors, resolutionContext)
         val compiledFields = fieldCompiler.compileAllFields()

         // Expressions on AnonymousTypes are to support top-level declarations
         // of things like projection scope
         // eg find { ... } as { ... }[] by [SomeCollectionToIterate]
         val expression = if (anonymousTypeDefinition.accessor()?.scalarAccessorExpression() != null) {
            ExpressionCompiler(
               this,
               typeChecker,
               errors,
               fieldCompiler
            ).compileScalarAccessor(anonymousTypeDefinition.accessor().scalarAccessorExpression())
               .collectErrors(errors)
               .map { accessor ->
                  if (accessor is Expression) {
                     accessor
                  } else {
                     // Not supporting Accessor expressons here, as we're trying
                     // to capture top-level response object expressions.
                     // However, can enrich this in future if required.
                     null
                  }
               }
               .getOrElse { null }
         } else null
         compiledFields to expression
      }

      val fieldsFromConcreteProjectedToType = resolutionContext.concreteProjectionTypeContext?.let {
         this.parseType(namespace, it).map { type ->
            (type as ObjectType?)?.fields
         }
      }


      val anonymousTypeFields = if (fieldsFromConcreteProjectedToType is Either.Right) {
         fieldsFromConcreteProjectedToType.value?.let { fields.plus(it) } ?: fields
      } else {
         fields
      }


      val registeredType = this.typeSystem.register(
         ObjectType(
            QualifiedName(namespace, typeName).fullyQualifiedName,
            ObjectTypeDefinition(
               fields = anonymousTypeFields.toSet(),
               annotations = annotations.toSet(),
               modifiers = listOf(),
               formatAndOffset = null,
               inheritsFrom = listOfNotNull(resolutionContext.baseType),
               expression = expression,
               compilationUnit = anonymousTypeDefinition.toCompilationUnit(),
               isAnonymous = true
            )
         )
      )
      val isDeclaredAsCollection = anonymousTypeDefinition.arrayMarker() != null
      return if (isDeclaredAsCollection) {
         ArrayType.of(registeredType, anonymousTypeDefinition.toCompilationUnit())
            .right()
      } else {
         registeredType.right()
      }


   }


   private fun parseTypeDoc(content: String?): String? {
      if (content == null) {
         return null
      }

      return content.removeSurrounding("[[", "]]").trimIndent().trim()
   }

   private fun parseColumnName(content: String): String {
      return content.trim('"')
   }

   fun parseTypeInheritance(
      namespace: Namespace,
      listOfInheritedTypes: ListOfInheritedTypesContext?
   ): List<Type> {
      // All types inherit from Any, unless declared otherwise.
      if (listOfInheritedTypes == null) return INHERITS_FROM_ANY
      return listOfInheritedTypes.typeReference().mapNotNull { typeTypeContext ->

         parseInheritedType(namespace, typeTypeContext) {
            when (it) {
               is EnumType -> CompilationError(typeTypeContext.start, "A type cannot inherit from an enum").asList()
                  .left()
               is AnnotationType -> CompilationError(typeTypeContext.start, "A type cannot inherit from an annotation").asList()
                  .left()

               else -> requireNotConcept(it, typeTypeContext, "an inherited type of a model or type")
            }
         }

      }.distinct()
   }

   private fun parseEnumInheritance(
      namespace: Namespace,
      enumInheritedTypeContext: EnumInheritedTypeContext?
   ): Type? {
      if (enumInheritedTypeContext == null) return null

      val typeTypeContext = enumInheritedTypeContext.typeReference()
      return parseInheritedType(namespace, typeTypeContext) {
         when (it) {
            !is EnumType -> CompilationError(typeTypeContext.start, "An Enum can only inherit from an Enum").asList()
               .left()

            else -> it.right()
         }
      }

   }

   internal inline fun parseInheritedType(
      namespace: Namespace,
      typeTypeContext: TypeReferenceContext,
      filter: (Type) -> Either<List<CompilationError>, Type>
   ): Type? {
      val inheritedTypeOrError = parseType(namespace, typeTypeContext)

      val inheritedEnumTypeOrError = if (inheritedTypeOrError.isRight()) {
         filter(inheritedTypeOrError.getOrElse { null }!!)
      } else inheritedTypeOrError

      return inheritedEnumTypeOrError
         .getOrElse {
            this.errors.addAll(it)
            null
         }
   }


   fun parseModifiers(typeModifier: MutableList<TypeModifierContext>): List<Modifier> {
      return typeModifier.map { Modifier.fromToken(it.text) }
   }

   internal fun collateAnnotations(annotations: List<AnnotationContext>): List<Annotation> {
      val result = annotations.map { annotation ->
         val annotationName = annotation.qualifiedName().text
         val annotationType = resolveUserType(
            namespaceOf(annotation),
            annotationName,
            annotation,
            symbolKind = SymbolKind.ANNOTATION
         )
            .wrapErrorsInList()
            .flattenErrors()

         mapAnnotationParams(
            annotation,
            annotationType.getOrNull() as? AnnotationType
         ).flatMap { annotationParameters ->

            val constructedAnonymousAnnotation = Annotation(annotationName, annotationParameters)
            val resolvedAnnotation = when (annotationType) {
               is Either.Left -> constructedAnonymousAnnotation.right()
               is Either.Right -> annotationType.flatMap { type ->
                  if (type is AnnotationType) {
                     buildTypedAnnotation(type, annotation, annotationParameters)
                  } else {
                     // We used to throw an error here.
                     // However, if a model field has an annotation against a type that exists in it's own right, it ends
                     // up being resolved, even though that's not the intent.
                     // eg:
                     // namespace foo {
                     //    type Id inherits String
                     //    model Thing {
                     //       @Id
                     //       id : Id
                     //    }
                     // The above was valid for a long time, as annotations weren't compiled,
                     // and we shouldn't break that behaviour
                     constructedAnonymousAnnotation.right()
//                     listOf(CompilationError(annotation.start, "${type.qualifiedName} is not an annotation type")).left()
                  }
               }
            }
            resolvedAnnotation

         }
      }

      return result.reportAndRemoveErrorList(errors)
   }

   private fun buildTypedAnnotation(
      type: AnnotationType,
      annotation: AnnotationContext,
      annotationParameters: Map<String, Any>
   ): Either<List<CompilationError>, Annotation> {
      return Annotation(type, annotationParameters).right()
   }

   private fun mapAnnotationParams(
      annotation: AnnotationContext,
      annotationType: AnnotationType?
   ): Either<List<CompilationError>, Map<String, Any>> {
      return when {
         annotation.elementValue() != null -> {
            val type = annotationType?.fieldOrNull("value")?.type ?: PrimitiveType.ANY
            parseElementValue(annotation.elementValue(), type).map { mapOf("value" to it) }
         }

         annotation.elementValuePairs() != null -> mapElementValuePairs(annotation.elementValuePairs(), annotationType)
         else -> emptyMap<String, Any>().right()// No params specified
      }.flatMap { annotationParams ->
         if (annotationType != null) {
            mapTypedAnnotationParams(annotation, annotationType, annotationParams)
         } else {
            annotationParams.right()
         }
      }
   }

   private fun mapTypedAnnotationParams(
      annotation: AnnotationContext,
      type: AnnotationType,
      annotationParameters: Map<String, Any>
   ): Either<List<CompilationError>, Map<String, Any>> {
      val mutableParams = annotationParameters.toMutableMap()
      val fieldErrors = type.allFields.mapNotNull { field ->
         // Apply defaults if value not provided
         if (!annotationParameters.containsKey(field.name) && !field.nullable) {
            if (field.accessor is LiteralExpression) {
               mutableParams[field.name] = (field.accessor as LiteralExpression).value
               null
            } else {
               CompilationError(
                  annotation.start,
                  "Annotation ${type.qualifiedName} requires member '${field.name}' which was not supplied"
               )
            }
         } else {
            val paramValue = mutableParams[field.name]
            val compilationError: CompilationError? = when {
               paramValue == null && field.nullable -> null
               paramValue == null && !field.nullable -> CompilationError(
                  annotation.start,
                  "Annotation ${type.qualifiedName}  member '${field.name}' is defined as not nullable but no value is provided"
               )

               Arrays.isArray(field.type) && paramValue !is List<*> -> CompilationError(
                  annotation.start,
                  "Annotation ${type.qualifiedName}  member '${field.name}' is defined as not nullable but no value is provided"
               )

               Arrays.isArray(field.type) && paramValue is List<*> -> {
                  val unwrappedType = Arrays.unwrapPossibleArrayType(field.type)
                  paramValue.firstNotNullOfOrNull { item ->
                     checkAnnotationParamValue(unwrappedType, item!!, annotation)
                  }
               }

               field.type is AnnotationType -> {
                  val (parsedParameterAnnotationType, annotationParamValue) = paramValue as Pair<Type, Map<String, Any>>
                  val error = typeChecker.assertIsAssignable(field.type, parsedParameterAnnotationType, annotation)
                  mutableParams[field.name] = annotationParamValue
                  error
               }

               else -> checkAnnotationParamValue(field.type, paramValue!!, annotation)
            }
            compilationError
         }
      }

      // Were there any parameters passed that we didn't expect?
      val unexpectedParamErrors =
         annotationParameters.filter { (parameterName, _) -> type.allFields.none { field -> field.name == parameterName } }
            .map { (parameterName, _) ->
               CompilationError(
                  annotation.start,
                  "Unexpected property - '${parameterName}' is not a member of ${type.qualifiedName}"
               )
            }
      val allErrors = unexpectedParamErrors + fieldErrors
      return if (allErrors.isEmpty()) {
         mutableParams.right()
      } else {
         allErrors.left()
      }
   }

   fun checkAnnotationParamValue(
      unwrappedFieldType: Type,
      paramValue: Any,
      annotationCtx: AnnotationContext
   ): CompilationError? {
      return when (unwrappedFieldType) {
         is EnumType -> {

            when {
               paramValue is EnumMember -> {
                  var compilationError: CompilationError? = null
                  typeChecker.ifAssignable(
                     unwrappedFieldType,
                     paramValue.enum,
                     annotationCtx
                  ) { paramValue }.onLeft { compilationError = it }
                  compilationError
               }

               unwrappedFieldType.hasValue(paramValue) -> null
               else -> {
                  val errorMessage =
                     "Invalid Value. $paramValue is not assignable to a parameter of Type ${unwrappedFieldType.toQualifiedName().parameterizedName}"
                  CompilationError(annotationCtx.start, errorMessage)
               }
            }
         }

         is AnnotationType -> {
            // an annotation type parameter has already been verified at this point.
            null
         }
         // Assuming
         else -> {
            if (!unwrappedFieldType.isScalar) {
               // we do type checks on objects when they're instatiated,
               // as after that we lose type information.
               // So, at this point, type checking has already passed
               null
            } else {
               var compilationError: CompilationError? = null
               val valueType = PrimitiveValues.getTaxiPrimitive(paramValue)
               val errorOrValidParam =
                  typeChecker.ifAssignable(unwrappedFieldType, valueType, annotationCtx) { paramValue }
               errorOrValidParam.onLeft { compilationError = it }
               compilationError
            }

         }
      }

   }

   private fun mapElementValuePairs(tokenRule: ElementValuePairsContext, annotationType: AnnotationType?): Either<List<CompilationError>, Map<String, Any>> {
      val pairs = tokenRule.elementValuePair() ?: return emptyMap<String, Any>().right()
      return pairs.map { keyValuePair ->
         val fieldName = keyValuePair.identifier().text.unescaped()
         // Note: a reference to a field on an annotation that isn't defined will result in a compilation error
         // but that's handled elsewhere.
         val type = annotationType?.fieldOrNull(fieldName)?.type ?: PrimitiveType.ANY
         parseElementValue(keyValuePair.elementValue(), type).map { parsedValue ->
            keyValuePair.identifier().text to parsedValue
         }
      }.invertEitherList().flattenErrors()
         .map { parsedAnnotationPropertyPairs: List<Pair<String, Any>> -> parsedAnnotationPropertyPairs.toMap() }
   }

   private fun parseElementValue(elementValue: ElementValueContext, elementType: Type): Either<List<CompilationError>, Any> {
      return when {
         elementValue.literal() != null -> elementValue.literal().value().right()
         elementValue.qualifiedName() != null -> resolveEnumMember(elementValue.qualifiedName())
         elementValue.objectValue() != null -> {
            ValueExpressionCompiler(expressionCompiler()).objectValueAsExpression(
               elementValue.objectValue(),
               elementType
            ).flatMap { expression ->
               when (expression) {
                  is ObjectLiteralExpression -> {
                     // MP : 13-Aug-=25
                     // As below, preferrable to use a typedValue here, but
                     // to be consistent with the current implementaiton, just returning the value.

                     // However, run the type checker before we lose type information
                     typeChecker.ifAssignableOrErrorList(expression.returnType, elementType, elementValue) {
                        expression.asTypedValue().value
                     }.flatMap { value ->
                        value?.right() ?: elementValue.createInternalError("Expected a value to be present here, but was null")
                     }
                  }
                  else -> elementValue.createInternalError("Expected an object literal expression, but found ${expression::class.simpleName}")
               }
            }
         }
         elementValue.valueArray() != null -> {
            expressionCompiler().parseValueArray(elementValue.valueArray(), null)
               .map { value ->
                  // MP : 31-Jul-24
                  // We removed some duplication from the grammar. This previously returnred a
                  // list of values.
                  // It now contains a newer LiterayArray type, which is a
                  // list of expressions.
                  // In time, we may wish to adopt this for annotations, but
                  // for now make backwards comaptiable by downgrading to a list of values
                  if (value is LiteralArray) {
                     value.toListOfValues()
                  } else {
                     error("Expected a LiteralArray here, but was ${value::class.simpleName}")
                  }
               }
         }//elementValue.literalArray().value().right()
         elementValue.annotation() != null -> {
            val annotation = elementValue.annotation()
            resolveUserType(
               namespaceOf(annotation),
               annotation.qualifiedName().text,
               annotation,
               symbolKind = SymbolKind.ANNOTATION
            )
               .wrapErrorsInList()
               .flattenErrors()
               .flatMap { annotationType ->
                  mapAnnotationParams(annotation, annotationType as? AnnotationType)
                     .map { Pair(annotationType, it) }
               }.wrapErrorsInList().flattenErrors()
         }
         else -> error("Unhandled element value: ${elementValue.text}")
      }
   }

   private fun parseTypeOrVoid(
      namespace: Namespace,
      returnType: OperationReturnTypeContext?,
      typeArgumentsInScope: List<TypeArgument> = emptyList()
   ): Either<List<CompilationError>, Type> {
      return if (returnType == null) {
         VoidType.VOID.right()
      } else {
         parseType(namespace, returnType.typeReference(), typeArgumentsInScope)
      }
   }

   internal fun parseTypeOrUnionType(
      typeReference: NullableTypeReferenceContext,
      typeArgumentsInScope: List<TypeArgument> = emptyList()

   ): Either<List<CompilationError>, Type> {
      return when {
         typeReference.typeReference() != null -> parseType(
            namespaceOf(typeReference),
            typeReference.typeReference(),
            typeArgumentsInScope
         )

         typeReference.unionType() != null -> parseUnionType(typeReference.unionType(), typeArgumentsInScope)
         typeReference.intersectionType() != null -> parseIntersectionType(
            typeReference.intersectionType(),
            typeArgumentsInScope
         )

         else -> listOf(CompilationError(typeReference.toCompilationUnit(), "Type expected")).left()
      }
   }

   private fun parseUnionType(
      unionType: UnionTypeContext,
      typeArgumentsInScope: List<TypeArgument>
   ): Either<List<CompilationError>, Type> {
      return SumTypeCompiler(this).parseSumType(unionType.typeReference(), typeArgumentsInScope, unionType)
   }

   private fun parseIntersectionType(
      intersectionType: IntersectionTypeContext,
      typeArgumentsInScope: List<TypeArgument>
   ): Either<List<CompilationError>, Type> {
      return SumTypeCompiler(this).parseSumType(
         intersectionType.typeReference(),
         typeArgumentsInScope,
         intersectionType,
      )
   }


   internal fun parseType(
      namespace: Namespace,
      typeType: TypeReferenceContext,
      typeArgumentsInScope: List<TypeArgument> = emptyList()
   ): Either<List<CompilationError>, Type> {
      return typeOrError(namespace, typeType, typeArgumentsInScope)
   }

   internal fun parseTypeOrFunction(
      typeType: FieldTypeDeclarationContext,
      typeArgumentsInScope: List<TypeArgument> = emptyList()
   ): Either<List<CompilationError>, ImportableToken> {
      return resolveTypeOrFunction(
         typeType.typeExpression().nullableTypeReference(),
         typeType
      )
   }


   internal fun parseTypeMemberRefrence(
      namespace: Namespace,
      memberSourceTypeType: TypeReferenceContext, //? Not sure if this is the correct typ
      memberReference: MemberReferenceContext
   ):
      Either<List<CompilationError>, Pair<QualifiedName, Type>> {
      val memberTypeType = memberReference.typeReference()
      val sourceTypeName = try {
         QualifiedName.from(lookupSymbolByName(memberSourceTypeType)).right()
      } catch (e: Exception) {
         CompilationError(
            memberReference.start,
            "Only Model AttributeReference expressions (SourceType::FieldType) are allowed for views"
         ).asList().left()
      }
      return sourceTypeName.flatMap { memberSourceType ->
         this.parseType(namespace, memberTypeType).flatMap { memberType ->
            Pair(memberSourceType, memberType).right()
         }
      }
   }

   /**
    * Parses a projection scope declaration.
    * eg:
    *
    * } as (lead: Actor = first(Actor[])) -> {
    */
   fun parseProjectionScope(
      expressionInputs: ExpressionInputsContext?,
      projectionSourceType: FieldTypeSpec,
      arguments: List<Argument>
   ): Either<List<CompilationError>, List<ProjectionFunctionScope>> {
      if (expressionInputs == null || expressionInputs.expressionInput().isEmpty()) {
         // MP: 2-Feb-23 : That was projectionSourceType.type
         // But have changed it, because in inline projections of entires, we're receiving
         // the array.
         // This might break something.
         return listOf(ProjectionFunctionScope.implicitThis(projectionSourceType.projectionType)).right()
      }
      val inputs = mutableListOf<ProjectionFunctionScope>()
      return expressionInputs.expressionInput().map { input ->
         val identifier = input.identifier()?.text ?: ProjectionFunctionScope.THIS
         resolveExpressionInputType(input.nullableTypeReference()).flatMap { inputType ->
            when {
               // type, and expression as assignment
               // as (lead: Actor = first(Actor[]))
               input.accessor() != null -> {
                  val expression = input.accessor()?.scalarAccessorExpression()?.expressionGroup()
                  if (expression == null) {
                     listOf(
                        CompilationError(
                           input.accessor().toCompilationUnit(),
                           "An internal error occurred: Expected an expression group here"
                        )
                     ).left()
                  } else {
                     resolveProjectionScopeInputExpression(identifier, expression, inputType, arguments + inputs)
                  }
               }
               // Inferred Type from Expression
               // eg:
               //  } as (lead: first(Actor[])) -> {
               input.expressionGroup() != null -> resolveProjectionScopeInputExpression(
                  identifier,
                  input.expressionGroup(),
                  inputType,
                  arguments + inputs
               )
               // Just the type
               // eg:
               // } as (src:Film) -> {
               inputType != null && input.expressionGroup() == null -> {
                  ProjectionFunctionScope(identifier, inputType, expression = null).right()
               }

               else -> {
                  listOf(
                     CompilationError(input.toCompilationUnit(), "Expcted either a type or an expression here")
                  ).left()
               }
            }
         }.map { scope ->
            // Collate the inputs, so that inputA can refer to inputB
            inputs.add(scope)
            scope
         }
      }.invertEitherList().flattenErrors()
   }

   private fun resolveProjectionScopeInputExpression(
      identifier: String,
      expressionGroup: ExpressionGroupContext,
      targetType: Type?,
      scopedArguments: List<Argument> = emptyList()
   ): Either<List<CompilationError>, ProjectionFunctionScope> {
      return expressionCompiler(scopedArguments = scopedArguments).compile(expressionGroup, targetType)
         .map { expression -> ProjectionFunctionScope(identifier, expression.returnType, expression) }

   }

   private fun resolveExpressionInputType(input: NullableTypeReferenceContext?): Either<List<CompilationError>, Type?> {
      return if (input == null) {
         (null).right()
      } else {
         parseTypeOrUnionType(input)
      }
   }

   fun parseAnonymousType(
      namespace: String,
      anonymousTypeDefinition: AnonymousTypeDefinitionContext,
      anonymousTypeName: String = NameGenerator.generate(),
      resolutionContext: ResolutionContext = ResolutionContext(),
   ): Either<List<CompilationError>, Type> {
      return compileAnonymousType(namespace, anonymousTypeName, anonymousTypeDefinition, resolutionContext)
   }

   /**
    * Parses a type declaration for a field (if it exists), or
    * the function / expression declaration if no type is present.
    */
   internal fun fieldTypeSpecOrError(
      fieldTypeContext: FieldTypeDeclarationContext,
      fieldCompiler: FieldCompiler
   ): Either<List<CompilationError>, FieldTypeSpec> {
      val namespace = namespaceOf(fieldTypeContext)
      return when {
         fieldTypeContext.inlineInheritedType() != null -> compileInlineInheritedType(
            namespace,
            fieldTypeContext
         ).map { FieldTypeSpec.forType(it) }

         fieldTypeContext.typeExpression() == null -> {
            fieldTypeContext.createCompilationError("Expected a type declaration here")
         }

         else -> {
            resolveTypeOrFunction(
               fieldTypeContext.typeExpression().nullableTypeReference(),
               fieldTypeContext
            )
//               .map { token ->
//                  if (token is Type && fieldTypeContext.typeExpression().nullableTypeReference().typeReference()?.arrayMarker() != null
//                  ) {
//                     ArrayType(token, fieldTypeContext.toCompilationUnit())
//                  } else {
//                     token
//                  }
//               }
               .flatMap { token: ImportableToken ->
                  when (token) {
                     is Type -> {
                        requireNotConcept(token, fieldTypeContext, "a field type")
                           .map { FieldTypeSpec.forType(it) }
                     }

                     is Function -> {
                        val inputs: Either<List<CompilationError>, List<Expression>> = when {
                           // The grammar makes it difficult to distinguish between a single-arg
                           // function call, and a Type constraint.
                           // The grammar will parse:
                           // starring : first(Person[])
                           // as a parameterContraint with an expression group.
                           // However, we actually want to resolve Person[] as an input to a function.
                           fieldTypeContext.typeExpression().parameterConstraint()?.expressionGroup() != null -> {
                              val expressionGroup =
                                 fieldTypeContext.typeExpression().parameterConstraint().expressionGroup()
                              val expression = expressionCompiler(fieldCompiler).compile(expressionGroup)
                                 .map { expression -> listOf(expression) }
                              expression
                           }
                           // At this point, there were no argument provided.
                           // (Otherwise we'd have ended up in a different part of the parse tree).
                           // So, it's a no-arg function
                           // Therefore, this should only ever happen if there are other compilation errors
                           token.parameters.isNotEmpty() -> {
                              listOf(
                                 CompilationError(
                                    fieldTypeContext.toCompilationUnit(),
                                    "Function ${token.qualifiedName} expects ${token.parameters.size} parameters, but none were provided"
                                 )
                              )
                                 .left()
                           }

                           else -> emptyList<Expression>().right()
                        }
                        inputs.flatMap { inputArguments ->
                           val accessor = FunctionAccessorCompiler.buildAndResolveTypeArgumentsOrError(
                              token,
                              inputArguments,
                              targetType = token.returnType!!,
                              fieldTypeContext
                           ).map { FieldTypeSpec.forFunction(it) }
                           accessor
                        }

                     }

                     else -> error("Was not expecting a ImportableToken of type ${token::class.simpleName}")
                  }
               }

//            typeOrError(namespace, typeType.nullableTypeReference().typeReference(), typeArgumentsInScope)
         }
      }
   }

   internal fun typeOrError(
      typeType: TypeReferenceContext,
      typeArgumentsInScope: List<TypeArgument> = emptyList()
   ): Either<List<CompilationError>, Type> = typeOrError(namespaceOf(typeType), typeType, typeArgumentsInScope)


   internal fun typeOrError(
      namespace: Namespace,
      typeType: TypeReferenceContext,
      typeArgumentsInScope: List<TypeArgument> = emptyList()
   ): Either<List<CompilationError>, Type> {
      val referencedGenericTypeArgument = typeArgumentsInScope.firstOrNull {
         it.declaredName == typeType.qualifiedName().identifier().text()
      }
      return when {
         referencedGenericTypeArgument != null -> referencedGenericTypeArgument.right()
         typeType.qualifiedName() != null -> resolveUserType(
            namespace,
            typeType.qualifiedName(),
            typeType.typeArguments(),
            typeArgumentsInScope = typeArgumentsInScope
         )
//         typeType.primitiveType() != null -> PrimitiveType.fromDeclaration(typeType.getChild(0).text).right()
         else -> TODO("Unhandled when branch in typeOrError for typeContext with text ${typeType.text}")
      }.map { type ->
         // MP 28-Sept This is a recent bugfix, where previously all callers
         // had to check and wrap the T[] into an array type.
         // However, that's inconsistent with the return type Of Array<T> and T[].
         // So, fixing it here.
         // It's possible that leads to failing tests where we're ending up with T[][].
         // If so, fix the call site.  I've tried to find them all, but may have missed one.
         if (typeType.arrayMarker() != null) {
            ArrayType(type, typeType.toCompilationUnit())
         } else {
            type
         }
      }
   }

   internal fun resolveGenericTypeArgument(
      declaringTypeOrFunctionName: String,
      referencedGenericTypeArgument: TypeReferenceContext
   ): TypeArgument {
      val typeName = listOf(declaringTypeOrFunctionName, "$", referencedGenericTypeArgument.text).joinToString("")
      return TypeArgument(
         qualifiedName = typeName,
         declaredName = referencedGenericTypeArgument.text,
         compilationUnits = referencedGenericTypeArgument.toCompilationUnits()
      )

   }

   fun parseTypeFormat(
      annotations: List<Annotation>,
      declaredType: Type,
      ctx: ParserRuleContext
   ): Either<List<CompilationError>, FormatsAndZoneOffset?> {

      val formatAnnotations =
         annotations.filter { it.type?.qualifiedName == BuiltInTypes.FormatAnnotation.name.fullyQualifiedName }
      if (formatAnnotations.isEmpty()) {
         return (null as? FormatsAndZoneOffset?).right()
      }
      val offsets = formatAnnotations.map { it.parameter("offset") as Int }
         .filter { it != 0 }
         .distinct()
      val formats = formatAnnotations.mapNotNull { it.parameter("value") as String? }
      if (offsets.size > 1) {
         return listOf(
            CompilationError(
               ctx.toCompilationUnit(),
               "It is invalid to declare multiple offsets for a format."
            )
         ).left()
      }
      val offset = offsets.singleOrNull()
      if (offset != null) {
         if (offset != 0 && !declaredType.inheritsFrom(PrimitiveType.INSTANT)) {
            return listOf(
               CompilationError(
                  ctx.toCompilationUnit(),
                  "Offset is only applicable to Instant based types"
               )
            ).left()
         }
         //// https://en.wikipedia.org/wiki/List_of_UTC_time_offsets
         if (offset > 840 || offset < -720) {
            return listOf(
               CompilationError(
                  ctx.toCompilationUnit(),
                  "Offset value can't be larger than 840 (UTC+14) or smaller than -720 (UTC-12)"
               )
            ).left()
         }
      }
      return FormatsAndZoneOffset(formats, offset).right()
   }

   private fun compileInlineInheritedType(
      namespace: Namespace,
      typeType: FieldTypeDeclarationContext
   ): Either<List<CompilationError>, Type> {
      val inheritedTypeReference = typeType.inlineInheritedType().typeReference()
      return parseType(namespace, inheritedTypeReference).flatMap { inheritedType ->
         requireNotConcept(inheritedType, inheritedTypeReference, "an inherited type of a model or type")
      }.map { inlineInheritedType ->
         val declaredTypeName =
            typeType.typeExpression().nullableTypeReference().typeReference().qualifiedName().identifier().text()

         typeSystem.register(
            ObjectType(
               QualifiedName(namespace, declaredTypeName).fullyQualifiedName,
               ObjectTypeDefinition(
                  inheritsFrom = listOf(inlineInheritedType),
                  compilationUnit = typeType.toCompilationUnit()
               )
            )
         )
      }
   }

   private fun resolveUserType(
      namespace: Namespace,
      requestedTypeName: String,
      imports: List<QualifiedName>,
      context: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE
   ): Either<List<CompilationError>, Type> {
      return resolveUserToken(namespace, requestedTypeName, imports, context, symbolKind) { qualifiedTypeName ->
         if (tokens.containsUnparsedType(qualifiedTypeName, symbolKind)) {
            compileToken(qualifiedTypeName, context)
            typeSystem.getTypeOrError(qualifiedTypeName, context).wrapErrorsInList()
         } else {
            null
         }
      }.flatMap {
         if (it is Type) {
            it.right()
         } else {
            listOf(CompilationError(context.toCompilationUnit(), "Expected a type here")).left()
         }
      }
   }

   private fun resolveUserToken(
      namespace: Namespace,
      requestedTypeName: String,
      imports: List<QualifiedName>,
      context: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE,
      // Method which takes the resolved qualified name, and checks to see if there is an unparsed token.
      // If so, the method should compile the token and return the compilation result in the either.
      // If not, then the method should return null.
      unparsedCheckAndCompile: (String) -> Either<List<CompilationError>, ImportableToken>?
   ): Either<List<CompilationError>, ImportableToken> {
      // Note: Use requestedTypeName, as qualifying it to the local namespace didn't help
      val error = {
         Errors.unresolvedType(requestedTypeName, context.toCompilationUnit()).asList()
      }
      return attemptToLookupSymbolByName(namespace, requestedTypeName, context, symbolKind)
         .wrapErrorsInList()
         .flatMap { qualifiedTypeName ->
            if (typeSystem.contains(qualifiedTypeName, symbolKind)) {
               return@flatMap typeSystem.getTokenOrError(qualifiedTypeName, context, symbolKind)
                  .wrapErrorsInList()
                  .flatMap { importableToken ->
                     if (importableToken is DefinableToken<*> && !importableToken.isDefined) {
                        unparsedCheckAndCompile(qualifiedTypeName) ?: importableToken.right()
                     } else {

                        importableToken.right()
                     }
                  }
            }

            // Check to see if the token is unparsed, and
            // ccmpile if so
            val compilationResult = unparsedCheckAndCompile(qualifiedTypeName)
            if (compilationResult != null) {
               return@flatMap compilationResult
            }

            if (ArrayType.isArrayTypeName(requestedTypeName)) {
               return@flatMap ArrayType.untyped().right()
            }

            if (StreamType.isStreamTypeName(requestedTypeName)) {
               return@flatMap StreamType.untyped().right()
            }
            if (MapType.isMapTypeName(requestedTypeName)) {
               return@flatMap MapType.untyped().right()
            }
            if (TypeReference.isTypeReferenceTypeName(requestedTypeName)) {
               return@flatMap TypeReference.untyped().right()
            }

            val requestedNameIsQualified = requestedTypeName.contains(".")
            if (!requestedNameIsQualified) {
               val importedTypeName = imports.firstOrNull { it.typeName == requestedTypeName }
               if (importedTypeName != null) {
                  typeSystem.getTokenOrError(importedTypeName.parameterizedName, context).wrapErrorsInList()
               } else {
                  error().left()
               }
            } else {
               error().left()
            }
         }
   }

   private fun resolveUserType(
      namespace: Namespace,
      className: QualifiedNameContext,
      typeArgumentCtx: TypeArgumentsContext? = null,
      symbolKind: SymbolKind = SymbolKind.TYPE,
      typeArgumentsInScope: List<TypeArgument> = emptyList()
   ): Either<List<CompilationError>, Type> {
      val typeArgumentTokens = typeArgumentCtx?.typeReference() ?: emptyList()
      return typeArgumentTokens.map { typeArgument ->
         parseType(namespace, typeArgument, typeArgumentsInScope)
            .flatMap { requireNotConcept(it, typeArgument, "a type argument") }
      }
         .invertEitherList()
         .flattenErrors()
         .flatMap { typeArguments ->
            resolveUserType(namespace, className.identifier().text(), className, symbolKind)
               .flatMap { type ->
                  if (typeArgumentCtx == null) {
                     type.right()
                  } else {
                     if (type is Concept) {
                        Errors.withCode(
                           ErrorCodes.CONCEPT_GENERICS_UNSUPPORTED,
                           "${type.toQualifiedName().shortDisplayName} is a concept, and concepts don't take type arguments",
                           typeArgumentCtx.toCompilationUnit()
                        ).asList().left()
                     } else if (type !is GenericType) {
                        CompilationError(
                           typeArgumentCtx.start,
                           "Type ${type.qualifiedName} does not permit type arguments"
                        ).asList().left()
                     } else {
                        type.withParameters(typeArguments)
                           .mapLeft { listOf(CompilationError(typeArgumentCtx.start, it.message)) }
                     }
                  }
               }
         }
   }

   fun resolveUserType(
      namespace: Namespace,
      requestedTypeName: String,
      context: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE
   ): Either<List<CompilationError>, Type> {
      return resolveUserType(namespace, requestedTypeName, importsInSource(context), context, symbolKind)
   }

   internal fun resolveTypeOrFunction(
      typeArgumentCtx: NullableTypeReferenceContext,
      context: ParserRuleContext
   ): Either<List<CompilationError>, ImportableToken> {
      val type = parseTypeOrUnionType(typeArgumentCtx)

      return type.handleErrorWith { errors ->
         val tokenName = typeArgumentCtx.typeReference()?.qualifiedName()
         if (tokenName == null) {
            context.createInternalError("Expected a token name")
         }
         when {
            // If the only issue is that we couldn't find the type, check to see if it's a function
            errors.all { it.errorCode == ErrorCodes.UNRESOLVED_TYPE.errorCode } -> {
               resolveFunction(tokenName!!, context).mapLeft {
                  listOf(
                     Errors.unresolvedType(
                        tokenName.identifier().text(),
                        context.toCompilationUnit()
                     )
                  )
               }
            }
            // Otherwise, return the errors
            else -> errors.left()
         }
      }
   }

   /**
    * Looks up the first matched type (ie., not a namespace declaration)
    * in the symbol tree, if possible.
    */
   fun findBestMatchInSymbolTree(
      tokenName: String,
      context: ParserRuleContext
   ): Pair<TextFragmentWithCompiledToken, List<String>> {
      val (currentNamespace, imports) = getNamespaces(context)
      return this.typeSystem.symbolTree.getBestMatch(tokenName, currentNamespace, imports)
   }

   /**
    * Returns a pair of the current namespace, and the imports currently in scope
    */
   private fun getNamespaces(context: ParserRuleContext): Pair<Namespace, List<String>> {
      val topLevelObject = context.searchUpForRule(
         listOf(
            SingleNamespaceDocumentContext::class.java,
            MultiNamespaceDocumentContext::class.java
         )
      )
      val importTokens = when (topLevelObject) {
         is SingleNamespaceDocumentContext -> topLevelObject.importDeclaration()
         is MultiNamespaceDocumentContext -> topLevelObject.importDeclaration()
         else -> emptyList()
      }

      val importsInSource = importTokens.map { it.qualifiedName().text }
      val currentNamespace = namespaceOf(context)
      return currentNamespace to importsInSource
   }

   /**
    * Will resolve a dot-notated reference to the correct symbols,
    * forcing compilation along the way if requried.
    *
    * returns a series of tokens for the referenced symbols, or the compilation errors
    * if not able to fully resolve the entire chain
    */
   // An experimental approach that uses a full
   // tree of symbols to navigate 'dots' properly
   fun findInSymbolTree(
      tokenName: String,
      context: ParserRuleContext,
      compileIfRequired: Boolean = true
   ): Either<List<CompilationError>, List<TextFragmentWithCompiledToken>> {
      val (currentNamespace, importsInSource) = getNamespaces(context)
      val result = this.typeSystem.symbolTree.getSymbol(
         tokenName,
         currentNamespace,
         importsInSource,
         context = context,
         this,
         compileIfRequired
      )
      result.flatMap { symbols ->

         // MP: 9-Oct-24
         // ORB-678 ... see ExpressionTypesSpec - An expression type can be referenced before its inputs are referenced
         // Before we can return the symbols, we should ensure they've been compiled
         // Otherwise, attempts to use this symbol in things like expressions causes
         // incorrect compiler behaviour, as the token isn't really usable.
         // Note: Could this cause a stack overflow? Unsure.
         symbols.map { symbol ->
            if (symbol.value is ObjectType && !symbol.value.isDefined && compileIfRequired) {
               val typeName = symbol.value.toQualifiedName()
               val uncompiledToken = tokens.unparsedTypesByName[typeName.fullyQualifiedName]
               val tokenToCompile = when {
                  uncompiledToken == null -> {
                     listOf(
                        CompilationError(
                           context.toCompilationUnit(),
                           "An internal error occurred: A reference to $tokenName could not be compiled, as it's token was not found"
                        )
                     )
                        .left()
                  }

                  uncompiledToken.third !is TypeDeclarationContext -> {
                     listOf(
                        CompilationError(
                           context.toCompilationUnit(),
                           "An internal error occurred: Cannot compile $tokenName as it's token is not of the expected type - expected a TypeDeclarationContext, but got ${uncompiledToken.third::class.simpleName}"
                        )
                     )
                        .left()
                  }

                  else -> {
                     (uncompiledToken.third as TypeDeclarationContext).right()
                  }
               }

               // Compile the symbol
               tokenToCompile.flatMap { typeDeclaration ->
                  compileType(typeName.namespace, typeName.fullyQualifiedName, typeDeclaration)
                     .map {
                        // We've compiled the type, and there were no errors, so return the original
                        // symbol we were trying to look up from the symbol tree.
                        // It's now compiled
                        symbol
                     }
               }
            } else {
               symbol.right()
            }
         }.invertEitherList().flattenErrors()
      }
      return result
   }

   // TODO:
   // The "lookup" phase is now better implemented using a
   // symbolTree.
   // However, that doesn't currently address on-demand
   // compilation
   // Consider calling lookupSymbol().
   // We need to converge the two approaches
   internal fun resolveImportableToken(
      tokenName: String,
      context: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE_OR_FUNCTION
   ): Either<List<CompilationError>, ImportableToken> {
      val namespace = namespaceOf(context)
      return resolveUserToken(
         namespace,
         tokenName,
         importsInSource(context),
         context,
         symbolKind
      ) { qualifiedName ->
         val functionEntry = tokens.unparsedFunctions.find { (name, _, _) -> name == qualifiedName }
         if (symbolKind == SymbolKind.RELATIONSHIP) {
            getOrCompileRelationship(qualifiedName)
         } else if (functionEntry != null) {
            compileFunction(Pair(functionEntry.second, functionEntry.third), qualifiedName)
         } else if (tokens.containsUnparsedType(qualifiedName, SymbolKind.TYPE)) {
            compileToken(qualifiedName, context)
            typeSystem.getTypeOrError(qualifiedName, context).wrapErrorsInList()
               .map { it }
         } else if (tokens.containsUnparsedService(qualifiedName)) {
            getOrCompileService(qualifiedName)
         } else {
            null
         }
      }
   }

   private fun getOrCompileService(qualifiedName: String): Either<List<CompilationError>, Service> {
      return services.firstOrNull { it.qualifiedName == qualifiedName }?.right()
         ?: run {
            val (_, namespace, context) = tokens.unparsedServices.find { (name, _, _) -> name == qualifiedName }!!
            compileService(qualifiedName, Pair(namespace, context))
         }
   }
   /**
    * Given a service + operation call reference in the form of
    * ServiceName::OperationName or, just a service reference in the form of ServiceName,
    * will resolve both service and operation, returning compilation errors if encountered
    */
   fun resolveServiceAndOperation(
      serviceToken: TypeReferenceContext,
      operationName: String?,
      operationTokenRequired: Boolean,
      context: ParserRuleContext
   ): Either<List<CompilationError>, Pair<Service, ServiceMember?>> {
      return resolveImportableToken(
         serviceToken.qualifiedName(),
         context,
         SymbolKind.SERVICE
      )
         .flatMap { service ->
            fun compilationError(message: String): Either<List<CompilationError>, Nothing> {
               return listOf(CompilationError(serviceToken.start, message)).left()
            }

            if (service !is Service) return@flatMap compilationError("Expected a reference to a service.  ${service.qualifiedName} is not a service")
            if (operationName == null && operationTokenRequired) {
               return@flatMap compilationError("Mutations require a reference to services and operations in the form of ServiceName::operationName. No operation name was provided")
            }
            val operation = if (operationName != null) {
               if (!service.containsMember(operationName)) return@flatMap compilationError("Service ${service.qualifiedName} does not declare an operation $operationName")
               service.member(operationName)
            } else null
            (service to operation).right()
         }
   }

   internal fun resolveImportableToken(
      tokenName: QualifiedNameContext,
      context: ParserRuleContext,
      symbolKind: SymbolKind = SymbolKind.TYPE_OR_FUNCTION
   ): Either<List<CompilationError>, ImportableToken> {
      return resolveImportableToken(tokenName.identifier().text(), context, symbolKind)
   }

   internal fun resolveFunction(
      requestedFunctionName: QualifiedNameContext,
      context: ParserRuleContext
   ): Either<List<CompilationError>, Function> {
      return resolveImportableToken(requestedFunctionName, context)
         .map { it as Function }
   }

   internal fun resolveFunction(
      requestedFunctionName: String,
      context: ParserRuleContext
   ): Either<List<CompilationError>, Function> {
      return resolveImportableToken(requestedFunctionName, context)
         .map { it as Function }
   }

   /**
    * The same answer as [findNamespace], but remembered.
    * A rule that doesn't declare a namespace itself sits in the same namespace as its parent,
    * so as we walk up we record the answer for every rule we pass.  The next lookup from a
    * nearby part of the tree then stops as soon as it reaches one of them.
    */
   internal fun namespaceOf(context: RuleContext): String {
      namespaceByContext[context]?.let { return it }

      val rulesTakingNamespaceFromParent = mutableListOf<RuleContext>()
      var rule: RuleContext? = context
      var namespace: String? = null
      while (rule != null && namespace == null) {
         namespace = namespaceByContext[rule] ?: rule.declaredNamespaceHereOrBelow()
         if (namespace == null) {
            rulesTakingNamespaceFromParent.add(rule)
            rule = rule.parent
         }
      }

      val resolved = namespace ?: Namespaces.DEFAULT_NAMESPACE
      rulesTakingNamespaceFromParent.forEach { namespaceByContext[it] = resolved }
      return resolved
   }

   /**
    * The types imported by each source file, kept by file name.
    * We ask for these every time a type name is resolved, but there are only
    * ever a handful of files, so the answer is worth keeping.
    */
   private val importsBySourceName = mutableMapOf<String, List<QualifiedName>>()

   private fun importsInSource(context: ParserRuleContext): List<QualifiedName> {
      // Read the file name straight off the token, rather than context.source(),
      // which also copies out the source text we don't need here.
      val sourceName = SourceNames.normalize(context.start.inputStream.sourceName)
      return importsBySourceName.getOrPut(sourceName) { tokens.importedTypeNamesInSource(sourceName) }
   }


   private fun compileEnum(
      namespace: Namespace,
      typeName: String,
      ctx: EnumDeclarationContext
   ): Either<List<CompilationError>, EnumType> {
      return compileEnumTypeArguments(ctx.typeArguments()).flatMap { typeArgument ->
         compileEnumValues(namespace, typeName, ctx.enumConstants(), typeArgument).map { enumValues ->
            val basePrimitive = if (typeArgument == null) deriveEnumBaseType(enumValues) else null
            val valueType = typeArgument ?: basePrimitive
            ?: error("An internal error occurred - expected either a base primitive or a value type")

            val annotations = collateAnnotations(ctx.annotation())
            val inherits = parseEnumInheritance(namespace, ctx.enumInheritedType())
            val isLenient = ctx.lenientKeyword() != null
            val enumType = EnumType(
               typeName, EnumDefinition(
                  enumValues,
                  annotations,
                  ctx.toCompilationUnit(),
                  inheritsFrom = if (inherits != null) listOf(inherits) else INHERITS_FROM_ANY,
                  typeDoc = parseTypeDoc(ctx.typeDoc()),
                  isLenient = isLenient,
                  valueType = valueType
               )
            )
            typeSystem.register(enumType)
            enumType
         }
      }
   }

   private fun compileEnumTypeArguments(typeArguments: TypeArgumentsContext?): Either<List<CompilationError>, Type?> {
      if (typeArguments == null || typeArguments.typeReference().isNullOrEmpty()) {
         return null.right()
      }
      val typeReferences = typeArguments.typeReference()!!
      if (typeReferences.size != 1) {
         return listOf(CompilationError(typeArguments.toCompilationUnit(), "An enum supports at most 1 type argument"))
            .left()
      }
      return parseType(namespaceOf(typeArguments), typeReferences.single())
   }

   private fun deriveEnumBaseType(enumValues: List<EnumValue>): PrimitiveType {
      val distinctValueTypes = enumValues.map { it.value::class }.distinct()
      return if (distinctValueTypes.size != 1) {
         PrimitiveType.STRING
      } else {
         when (val type = distinctValueTypes.first()) {
            String::class -> PrimitiveType.STRING
            Int::class -> PrimitiveType.INTEGER
            else -> {
               log().warn("Enums of type ${type.simpleName} are not supported, falling back to String")
               PrimitiveType.STRING
            }
         }
      }
   }

   /**
    * Compiles the values listed in an enum extension.
    * Synonyms that can't be resolved are added to the compilation errors and left off the value.
    * Each value is returned with the parser context it was declared in, so its synonyms
    * can be registered once the extension has been accepted.
    */
   private fun compileEnumValueExtensions(enumConstants: EnumConstantExtensionsContext?): List<Pair<EnumValueExtension, EnumConstantExtensionContext>> {
      return enumConstants?.enumConstantExtension()?.map { constantExtension ->
         val synonyms = parseSynonyms(constantExtension.enumSynonymDeclaration())
            .getOrElse { synonymErrors ->
               errors.addAll(synonymErrors)
               emptyList()
            }
         EnumValueExtension(
            constantExtension.identifier().text,
            collateAnnotations(constantExtension.annotation()),
            synonyms,
            parseTypeDoc(constantExtension.typeDoc()),
            constantExtension.toCompilationUnit()
         ) to constantExtension
      } ?: emptyList()
   }

   private fun compileEnumValues(
      namespace: Namespace,
      enumQualifiedName: String,
      enumConstants: EnumConstantsContext?,
      valueType: Type?
   ): Either<List<CompilationError>, List<EnumValue>> {
      @Suppress("IfThenToElvis")
      return if (enumConstants == null) {
         emptyList<EnumValue>().right()
      } else {
         enumConstants.enumConstant().map { enumConstant ->
            val annotations = collateAnnotations(enumConstant.annotation())
            val name = unescape(enumConstant.identifier().text)
            val qualifiedName = "$enumQualifiedName.$name"
            when {
               enumConstant.enumValue()?.literal() != null -> enumConstant.enumValue()!!.literal().value().right()
               enumConstant.enumValue()?.objectValue() != null -> {
                  if (valueType == null) {
                     listOf(
                        CompilationError(
                           enumConstant.toCompilationUnit(),
                           "An enum that decalres an object value must declare a type - eg: enum MyEnum<MyValueType>"
                        )
                     )
                        .left()
                  } else {
                     // parsing object values in enums
                     val objectValue = enumConstant.enumValue().objectValue()
                     val errors = mutableListOf<CompilationError>()
                     val valueCompiler = ValueExpressionCompiler(ExpressionCompiler(this, this.typeChecker, errors))
                     valueCompiler.objectValueAsExpression(objectValue, valueType).flatMap { expression ->
                        if (expression !is ObjectLiteralExpression) {
                           listOf(
                              CompilationError(
                                 enumConstant.toCompilationUnit(),
                                 "An enum's value must be a literal"
                              )
                           )
                              .left()
                        } else {
                           expression.asTypedValue().right()
                        }
                     }

                  }
               }

               else -> name.right()
            }.flatMap { value ->
               // validate the value maps the value type
               when {
                  valueType == null -> value.right()
                  value !is TypedValue -> listOf(
                     CompilationError(
                        enumConstant.toCompilationUnit(),
                        "Value of $value is not assignable to type ${valueType!!.qualifiedName}"
                     )
                  )
                     .left()
                  // At this point, we have a TypedValue, and a Type that it's expected to be assignable to.
                  else -> typeChecker.ifAssignableOrErrorList(value.type, valueType, enumConstant) { value }
               }
            }.flatMap { value ->
               val isDefault = enumConstant.defaultKeyword() != null
               parseSynonyms(enumConstant.enumSynonymDeclaration()).map { synonyms ->
                  synonymRegistry.registerSynonyms(qualifiedName, synonyms, enumConstant)
                  EnumValue(
                     name,
                     value,
                     qualifiedName,
                     annotations,
                     synonyms,
                     parseTypeDoc(enumConstant.typeDoc()),
                     isDefault
                  )
               }
            }
         }.invertEitherList().flattenErrors()
            .flatMap { enumValues -> validateOnlySingleDefaultEnumValuePresent(enumValues, enumConstants) }
      }

   }

   private fun validateOnlySingleDefaultEnumValuePresent(
      enumValues: List<EnumValue>,
      token: EnumConstantsContext
   ): Either<List<CompilationError>, List<EnumValue>> {
      val defaults = enumValues.filter { it.isDefault }
      if (defaults.size > 1) {
         return listOf(
            CompilationError(
               token.start,
               "Cannot declare multiple default values - found ${defaults.joinToString { it.name }}"
            )
         ).left()
      } else {
         return enumValues.right()
      }
   }

   /**
    * Returns a set of references to enum values that this enum value declares a synonym to.
    * Note that because of compilation order, a result from this method guarantees that the
    * enum exists, but NOT that the value on the enum exists.
    * That's handled later when synonyms are resolved.
    */
   private fun parseSynonyms(synonymDeclaration: EnumSynonymDeclarationContext?): Either<List<CompilationError>, List<EnumValueQualifiedName>> {
      val declaredSynonyms =
         synonymDeclaration?.enumSynonymSingleDeclaration()?.let { listOf(it.qualifiedName()) }
            ?: synonymDeclaration?.enumSynonymDeclarationList()?.qualifiedName()
            ?: emptyList()
      return declaredSynonyms.map { synonym ->
         resolveEnumValueName(synonym)

      }.invertEitherList().flattenErrors()
   }

   /**
    * Returns an enum member - requires that the enum has already been compiled.
    * This asserts that both the enum exists, and that it contains the requested member.
    * Use resolveEnumValueName if you need to handle circular references, where the enum may not
    * have already been compiled.
    */
   fun resolveEnumMember(enumQualifiedNameReference: QualifiedNameContext): Either<List<CompilationError>, EnumMember> {
      return resolveEnumMember(enumQualifiedNameReference.identifier().text(), enumQualifiedNameReference)
   }

   /**
    * Returns an enum member - requires that the enum has already been compiled.
    * This asserts that both the enum exists, and that it contains the requested member.
    * Use resolveEnumValueName if you need to handle circular references, where the enum may not
    * have already been compiled.
    */
   fun resolveEnumMember(enumMemberName: String, token: ParserRuleContext): Either<List<CompilationError>, EnumMember> {
      return resolveEnumReference(enumMemberName, token) { enumType, enumValueName ->
         when {
            !enumType.isDefined -> {
               // This happens if there's an enum with a circular reference.
               // That's supported, but we defer
               CompilationError(
                  token.start,
                  "An internal error occurred processing ${enumType.qualifiedName}, attempting to resolve an EnumMember on a non-compiled enum - use resolveEnumValueName, or compile the enum first."
               ).asList().left()
            }

            !enumType.has(enumValueName) -> CompilationError(
               token.start,
               "${enumType.qualifiedName} does not have a member $enumValueName"
            ).asList().left()

            else -> enumType.member(enumValueName)
               .mapLeft { listOf(CompilationError(token.start, it)) }
         }
      }
   }

   /**
    * Returns an EnumValueQualifiedName.
    * At this point, it is guaranteed that the enum exists, but NOT that the value is present.
    * This is to support use cases where there are circular references (ie., synonyms where two enums point at each other).
    * If you don't need to support that usecase, use resolveEnumMember, which guarantees both the enum and the value.
    */
   private fun resolveEnumValueName(enumQualifiedNameReference: QualifiedNameContext): Either<List<CompilationError>, EnumValueQualifiedName> {
      return resolveEnumReference(enumQualifiedNameReference) { enumType, enumValueName ->
         EnumValue.enumValueQualifiedName(enumType, enumValueName).right()
      }
   }

   private fun <T> resolveEnumReference(
      name: String,
      parserRuleContext: ParserRuleContext,
      enumSelector: (EnumType, String) -> Either<List<CompilationError>, T>
   ): Either<List<CompilationError>, T> {
      // MP 11-Oct-24:
      // Rewrote this implementation to use the symbol tree, now that
      // an enum can have an object value (and therefore expressions can reference child properties)
//      val matchingSymbol2 = findInSymbolTree(name, parserRuleContext, compileIfRequired = false)
      val (matchedSymbol, unresolvedParts) = findBestMatchInSymbolTree(name, parserRuleContext)
      if (matchedSymbol.value is EnumType) {
         val enumValueName = unresolvedParts.first()
         return resolveUserType(
            namespaceOf(parserRuleContext),
            matchedSymbol.value.qualifiedName,
            parserRuleContext
         )
            .flatMap { enumType ->
               if (enumType is EnumType) {
                  enumSelector(enumType, enumValueName)
               } else {
                  CompilationError(parserRuleContext.start, "${enumType.qualifiedName} is not an Enum").asList()
                     .left()
               }
            }
      }
      return listOf(Errors.unresolvedType(name, parserRuleContext.toCompilationUnit())).left()
   }

   private fun <T> resolveEnumReference(
      enumQualifiedNameReference: QualifiedNameContext,
      enumSelector: (EnumType, String) -> Either<List<CompilationError>, T>
   ): Either<List<CompilationError>, T> {
      return resolveEnumReference(
         enumQualifiedNameReference.identifier().text(),
         enumQualifiedNameReference,
         enumSelector
      )
   }


   private fun compileEnumExtension(
      namespace: Namespace,
      typeRule: EnumExtensionDeclarationContext
   ): CompilationError? {
      val enumValues = compileEnumValueExtensions(typeRule.enumConstantExtensions())
      val annotations = collateAnnotations(typeRule.annotation())
      val typeDoc = parseTypeDoc(typeRule.typeDoc())

      return attemptToLookupSymbolByName(namespace, typeRule.identifier().text, typeRule)
         .flatMap { typeName ->
            val enum = typeSystem.getType(typeName) as EnumType
            enum.addExtension(EnumExtension(enumValues.map { it.first }, annotations, typeRule.toCompilationUnit(), typeDoc = typeDoc))
               .toCompilationError(typeRule.start)
               .map { extension ->
                  // Register synonyms the same way as synonyms declared on the enum itself,
                  // so they're also added to the other enum, and followed through chains
                  // (see applySynonymsToEnums()).
                  enumValues.forEach { (valueExtension, context) ->
                     synonymRegistry.registerSynonyms(
                        EnumValue.enumValueQualifiedName(enum, valueExtension.name),
                        valueExtension.synonyms,
                        context
                     )
                  }
                  extension
               }
         }.errorOrNull()
   }

   internal fun parseTypeDoc(content: TypeDocContext?): String? {
      return parseTypeDoc(content?.source()?.content)
   }

   private fun compileFunctions() {
      val compiledFunctions = this.tokens.unparsedFunctions
         .filterNot { (qualifiedName, _, _) -> hasMissingTokenMarker(qualifiedName) }
         .map { (qualifiedName, namespace, context) ->
            runCatchingDeclarationErrorsEither(context, qualifiedName) {
               compileFunction(Pair(namespace, context), qualifiedName)
            }
         }.invertEitherList()
         .flattenErrors()
         .collectErrors(errors)
   }

   private fun compileFunction(
      namespaceAndParserContext: Pair<Namespace, FunctionDeclarationContext>,
      qualifiedName: String
   ): Either<List<CompilationError>, Function> {
      if (typeSystem.isDefined(qualifiedName)) {
         // The function may have already been compiled
         // if it's been used inline.
         // That's ok, we can just return it out of the type system
         return typeSystem.getFunction(qualifiedName).right()
      }
      return FunctionCompiler(this).compileFunction(namespaceAndParserContext, qualifiedName)
         .map { function ->
            this.functions.add(function)
            function
         }

   }

   private fun compileRelationships() {
      this.tokens.unparsedRelationships
         .filterNot { (qualifiedName, _, _) -> hasMissingTokenMarker(qualifiedName) }
         .map { (qualifiedName, _, context) ->
            runCatchingDeclarationErrorsEither(context, qualifiedName) {
               getOrCompileRelationship(qualifiedName)!!
            }
         }.invertEitherList()
         .flattenErrors()
         .collectErrors(errors)
   }

   /**
    * Relationships can be referenced by concepts, which are compiled first,
    * so a relationship is compiled the first time it's needed.
    * Returns null if no relationship with this name is declared in the sources being compiled.
    */
   private fun getOrCompileRelationship(qualifiedName: String): Either<List<CompilationError>, Relationship>? {
      relationships.firstOrNull { it.qualifiedName == qualifiedName }?.let { return it.right() }
      val (_, namespace, context) = tokens.unparsedRelationships.find { (name, _, _) -> name == qualifiedName }
         ?: return null
      return RelationshipCompiler(this).compileRelationship(namespace, qualifiedName, context)
         .map { relationship ->
            relationships.add(relationship)
            relationship
         }
   }

   /**
    * Once every type and service is compiled, checks that models satisfy the concepts they declare,
    * and operations satisfy the intents they declare.
    */
   private fun validateOntology() {
      // Pass copies of the types and services, not functions that read them later.
      // The compiled document keeps this Satisfaction, and a function would keep this
      // whole TokenProcessor (parse trees, tokens and all) in memory along with it.
      // The copies see the same types and services as the compiled document, except
      // the unnamed types that queries create later - and those never declare `satisfies`.
      satisfaction = Satisfaction(
         types = typeSystem.typeList(includeImportedTypes = true),
         services = (importedServices() + services).toSet(),
         relationships = allRelationships()
      )
      val declarations = tokens.unparsedTypes
         .filterNot { (qualifiedName, _, _) -> hasMissingTokenMarker(qualifiedName) }
         .filter { (qualifiedName, _, _) -> typeSystem.isDefined(qualifiedName) }
         .map { (qualifiedName, _, context) -> typeSystem.getType(qualifiedName) to context }
      val relationshipDeclarations = tokens.unparsedRelationships
         .mapNotNull { (qualifiedName, _, context) ->
            relationships.firstOrNull { it.qualifiedName == qualifiedName }?.let { it to context }
         }
      errors.addAll(OntologyValidator(satisfaction).validate(declarations, services, relationshipDeclarations))
   }

   private fun compileIntents() {
      this.tokens.unparsedIntents
         .filterNot { (qualifiedName, _, _) -> hasMissingTokenMarker(qualifiedName) }
         .map { (qualifiedName, namespace, context) ->
            runCatchingDeclarationErrorsEither(context, qualifiedName) {
               IntentCompiler(this).compileIntent(namespace, qualifiedName, context)
                  .map { intent ->
                     intents.add(intent)
                     intent
                  }
            }
         }.invertEitherList()
         .flattenErrors()
         .collectErrors(errors)
   }

   private fun compileService(
      qualifiedName: String,
      serviceTokenPair: Pair<Namespace, ServiceDeclarationContext>
   ):
      Either<List<CompilationError>, Service> {
      val (_, serviceToken) = serviceTokenPair
      val serviceDoc = parseTypeDoc(serviceToken.typeDoc())
      val serviceLineage = if (serviceToken.serviceBody().lineageDeclaration() != null) {
         val lineageDeclaration = serviceToken.serviceBody().lineageDeclaration()
         val consumes = mutableListOf<ConsumedOperation>()
         val stores = mutableListOf<QualifiedName>()
         lineageDeclaration.lineageBody().lineageBodyMember().forEach { lineageBodyMemberContext ->
            when {
               lineageBodyMemberContext.consumesBody() != null -> {
                  val consumeQualifiedName = lineageBodyMemberContext.consumesBody().qualifiedName().text
                  val operationOrError =
                     typeSystem.getOperationOrError(consumeQualifiedName, lineageBodyMemberContext.consumesBody())
                  when (operationOrError) {
                     is Either.Left -> return operationOrError.value.asList().left()
                     is Either.Right -> consumes.add(operationOrError.value)
                  }
               }

               lineageBodyMemberContext.storesBody() != null -> {
                  val storeQualifiedName = lineageBodyMemberContext.storesBody().qualifiedName().text
                  if (!typeSystem.isDefined(storeQualifiedName)) {
                     return CompilationError(
                        lineageBodyMemberContext.storesBody().qualifiedName().start,
                        "unknown type $storeQualifiedName"
                     ).asList().left()
                  }
                  stores.add(QualifiedName.from(storeQualifiedName))

               }

               else -> {}
            }
         }

         val lineageAnnotations = collateAnnotations(lineageDeclaration.annotation())
         val lineageDoc = lineageDeclaration.typeDoc()
         ServiceLineage(
            consumes.toList(),
            stores.toList(),
            lineageAnnotations,
            lineageDeclaration.toCompilationUnits(),
            parseTypeDoc(lineageDoc)
         )
      } else {
         null
      }
      val members = serviceToken.serviceBody().serviceBodyMember().map { serviceBodyMember ->
         when {
            serviceBodyMember.serviceOperationDeclaration() != null -> compileOperation(qualifiedName, serviceBodyMember.serviceOperationDeclaration())
            serviceBodyMember.queryOperationDeclaration() != null -> compileQueryOperation(serviceBodyMember.queryOperationDeclaration())
            serviceBodyMember.tableDeclaration() != null -> compileTable(serviceBodyMember.tableDeclaration())
            serviceBodyMember.streamDeclaration() != null -> compileStream(serviceBodyMember.streamDeclaration())
            else -> error("Unhandled type of service member. ")
         }
      }
         .reportAndRemoveErrorList(errors)
      val dependentTypes = members.flatMap {
         it.annotations.mapNotNull { annotation -> annotation.type } +
            it.parameters.map { parameter -> parameter.type } +
            it.returnType
      }.map { it.toQualifiedName() }
      val service = Service(
         qualifiedName,
         members,
         collateAnnotations(serviceToken.annotation()),
         listOf(serviceToken.toCompilationUnit(dependentTypes)),
         serviceDoc,
         serviceLineage
      )
      this.services.add(service)
      this.typeSystem.registerToken(service)
      return service.right()

   }


   private fun compileServices() {
      val services = this.tokens.unparsedServices
         .filterNot { (qualifiedName, _, _) -> hasMissingTokenMarker(qualifiedName) }
         .map { (qualifiedName, _, context) ->
            runCatchingDeclarationErrorsEither(context, qualifiedName) {
               getOrCompileService(qualifiedName)
            }
         }

      services.invertEitherList()
         .flattenErrors()
         .collectErrors(errors)
   }

   private fun compileQueryOperation(queryOperation: QueryOperationDeclarationContext): Either<List<CompilationError>, QueryOperation> {
      val namespace = namespaceOf(queryOperation)
      return parseType(namespace, queryOperation.typeReference())
         .flatMap { requireNotConcept(it, queryOperation.typeReference(), "an operation return type") }
         .flatMap { returnType ->
            parseCapabilities(queryOperation).map { capabilities ->
               val name = queryOperation.identifier().text
               val grammar = queryOperation.queryGrammarName().identifier().text
               val operationParameters =
                  queryOperation.operationParameterList().operationParameter()
                     .mapIndexed { index, operationParameterContext ->
                        parseParameter(
                           namespace,
                           operationParameterContext,
                           paramIndex = index,
                           activeScopes = emptyList()
                        )
                     }.reportAndRemoveErrorList(errors)
               QueryOperation(
                  name = name,
                  annotations = collateAnnotations(queryOperation.annotation()),
                  grammar = grammar,
                  returnType = returnType,
                  compilationUnits = listOf(queryOperation.toCompilationUnit()),
                  typeDoc = parseTypeDoc(queryOperation.typeDoc()),
                  capabilities = capabilities,
                  parameters = operationParameters
               )
            }

         }
   }

   private fun compileStream(streamDeclaration: StreamDeclarationContext): Either<List<CompilationError>, ServiceMember> {
      val namespace = namespaceOf(streamDeclaration)
      return parseType(namespace, streamDeclaration.typeReference())
         .flatMap { returnType ->
            if (!StreamType.isStreamTypeName(returnType.toQualifiedName())) {
               listOf(
                  CompilationError(
                     streamDeclaration.toCompilationUnit(),
                     "A stream operation must return a type of Stream<T>. Consider returning Stream<${returnType.toQualifiedName().typeName}>"
                  )
               ).left()
            } else {
               val name = streamDeclaration.identifier().text
               Stream(
                  name = name,
                  annotations = collateAnnotations(streamDeclaration.annotation()),
                  returnType = returnType,
                  compilationUnits = listOf(streamDeclaration.toCompilationUnit()),
                  typeDoc = parseTypeDoc(streamDeclaration.typeDoc())
               ).right()
            }
         }
   }

   private fun compileTable(tableDeclaration: TableDeclarationContext): Either<List<CompilationError>, ServiceMember> {
      val namespace = namespaceOf(tableDeclaration)
      return parseType(namespace, tableDeclaration.typeReference())
         .flatMap { returnType ->
            if (!ArrayType.isTypedCollection(returnType.toQualifiedName())) {
               listOf(
                  CompilationError(
                     tableDeclaration.toCompilationUnit(),
                     "A table operation must return an array. Consider returning ${returnType.toQualifiedName().typeName}[]"
                  )
               ).left()
            } else {
               val name = tableDeclaration.identifier().text
               Table(
                  name = name,
                  annotations = collateAnnotations(tableDeclaration.annotation()),
                  returnType = returnType,
                  compilationUnits = listOf(tableDeclaration.toCompilationUnit()),
                  typeDoc = parseTypeDoc(tableDeclaration.typeDoc())
               ).right()
            }
         }
   }

   private fun parseCapabilities(queryOperation: QueryOperationDeclarationContext): Either<List<CompilationError>, List<QueryOperationCapability>> {
      return queryOperation.queryOperationCapabilities().queryOperationCapability().map { capabilityContext ->
         when {
            capabilityContext.queryFilterCapability() != null -> {
               val filterOperations =
                  capabilityContext.queryFilterCapability().filterCapability().map { filterCapability ->
                     Operator.parse(filterCapability.text)
                  }
               FilterCapability(filterOperations).right()
            }

            else -> {
               try {
                  SimpleQueryCapability.parse(capabilityContext.text).right()
               } catch (e: Exception) {
                  // Have hard-coded filter into the error message here, as it's not handled by the enum.  Probably gonna bite us at some point...
                  CompilationError(
                     queryOperation.start,
                     "Unable to parse '${capabilityContext.text}' to a query capability.  Expected one of filter, ${
                        SimpleQueryCapability.values().joinToString { it.symbol }
                     }"
                  ).left()
               }
            }
         }
      }.invertEitherList()
   }

   private fun compileOperation(
      serviceName: String,
      operationDeclaration: ServiceOperationDeclarationContext
   ): Either<List<CompilationError>, Operation> {
      val signature = operationDeclaration.operationSignature()
      val namespace = namespaceOf(operationDeclaration)
      val typeArguments = (signature.typeArguments()?.typeReference() ?: emptyList())
         .map { resolveGenericTypeArgument(serviceName + "$" + signature.identifier().text, it) }
      return parseTypeOrVoid(namespace, signature.operationReturnType(), typeArguments)
         .flatMap { requireNotConcept(it, signature.operationReturnType() ?: signature, "an operation return type") }
         .flatMap { returnType ->
            val scope = operationDeclaration.operationScope()?.text
            val operationParameters = signature.parameters().mapIndexed { index, operationParameterContext ->
               parseParameter(namespace, operationParameterContext, typeArguments, paramIndex = index, activeScopes = emptyList())
            }.reportAndRemoveErrorList(errors)

            parseOperationContract(signature, operationParameters, returnType).map { contract ->
               Operation(
                  name = signature.identifier().text,
                  scope = OperationScope.forToken(scope),
                  annotations = collateAnnotations(operationDeclaration.annotation()),
                  parameters = operationParameters,
                  compilationUnits = listOf(operationDeclaration.toCompilationUnit()),
                  returnType = returnType,
                  contract = contract,
                  typeDoc = parseTypeDoc(operationDeclaration.typeDoc()),
                  satisfiedIntents = SatisfiesCompiler(this)
                     .compileOperationSatisfies(signature.identifier().text, operationDeclaration.satisfiesClause()),
                  typeArguments = typeArguments
               )
            }
         }.map { operation ->
            errors.addAll(linter.lint(operation))
            operation
         }
   }

   internal fun parseParameter(
      namespace: Namespace,
      operationParameterContext: OperationParameterContext,
      typeArgumentsInScope: List<TypeArgument> = emptyList(),
      // When parsing paraeters that are lambdas we need a useful name
      anonymousParameterTypeName: String? = null,
      // If the param is unnamed, we assign a name based on index.
      paramIndex: Int,
      activeScopes: List<Argument>,
      // Concepts can't be constructed, so aren't permitted as parameters of operations and functions.
      // Intents are the exception, as their parameters describe data, rather than values being passed.
      permitConcepts: Boolean = false
   ): Either<List<CompilationError>, lang.taxi.services.Parameter> {
      val paramTypeOrError: Either<List<CompilationError>, Type> =
         if (operationParameterContext.nullableTypeReference()?.typeReference() != null) {
            parseType(
               namespace,
               operationParameterContext.nullableTypeReference().typeReference(),
               typeArgumentsInScope
            )
         } else if (operationParameterContext.lambdaSignature() != null) {
            parseLambdaTypeParameter(
               operationParameterContext.lambdaSignature(),
               typeArgumentsInScope,
               anonymousParameterTypeName
            )
         } else {
            error("Unhandled branch in parameter parsing")
         }

      return paramTypeOrError.flatMap { paramType ->
         if (permitConcepts) paramType.right()
         else requireNotConcept(paramType, operationParameterContext, "a parameter type")
      }.flatMap { paramType ->
         mapConstraints(
            operationParameterContext.expressionGroup(),
            null,
            listOf(InstanceArgument(paramType)) // expose the param as "this" in expressions
         ).flatMap { constraints ->
            compileNullableExpression(
               expressionGroup = operationParameterContext.parameterDefaultValue()?.expressionGroup(),
               fieldCompiler = null,
               activeScopes = listOf(InstanceArgument(paramType)) + activeScopes, // expose the param as "this" in expressions
               targetType = paramType
            ).map { defaultValue ->
               val isNullable = operationParameterContext.nullableTypeReference()?.Nullable() != null
               val typeDoc = parseTypeDoc(operationParameterContext.typeDoc())
               val isVarargs = operationParameterContext.varargMarker() != null
               lang.taxi.services.Parameter(
                  annotations = collateAnnotations(operationParameterContext.annotation()),
                  type = paramType,
                  name = operationParameterContext.parameterName()?.identifier()?.text ?: "p${paramIndex}",
                  constraints = constraints,
                  isVarArg = isVarargs,
                  typeDoc = typeDoc,
                  nullable = isNullable,
                  defaultValue = defaultValue
               )
            }

         }
      }
   }


   private fun parseLambdaTypeParameter(
      lambdaSignature: LambdaSignatureContext,
      typeArgumentsInScope: List<TypeArgument>,
      anonymousParameterTypeName: String?
   ): Either<List<CompilationError>, Type> {
      return lambdaSignature.expressionInputs().expressionInput().map { inputType ->
         parseType(
            namespaceOf(lambdaSignature),
            inputType.nullableTypeReference().typeReference(),
            typeArgumentsInScope
         )
      }.invertEitherList().flattenErrors().flatMap { inputTypes ->
         parseType(
            namespaceOf(lambdaSignature),
            lambdaSignature.typeReference(),
            typeArgumentsInScope
         ).map { returnType ->
            LambdaExpressionType(
               qualifiedName = anonymousParameterTypeName!!,
               inputTypes,
               returnType,
               lambdaSignature.toCompilationUnits()
            )
         }
      }
   }

   internal fun parseOperationContract(
      signature: OperationSignatureContext,
      parameters: List<lang.taxi.services.Parameter>,
      returnType: Type,
   ): Either<List<CompilationError>, OperationContract?> {
      val returnTypeExpression = signature.operationReturnType()
         ?.expressionGroup()
      val hasReturnTypeSpreadOperator = signature.operationReturnType()?.SPREAD_OPERATOR() != null
      val returnValueOriginExpression = signature.operationReturnType()?.operationReturnValueOriginExpression()
      if (returnValueOriginExpression == null && returnTypeExpression == null && !hasReturnTypeSpreadOperator) {
         return null.right()
      }

      val arguments: List<Argument> = parameters +
         InstanceArgument(returnType)


      val expressionCompiler = expressionCompiler(
         null,
         arguments
      )

      return OperationConstraintConverter(
         returnTypeExpression,
         returnValueOriginExpression,
         expressionCompiler,
         hasReturnTypeSpreadOperator,
         parameters,
         signature.operationReturnType()!!
      ).constraints().map { constraints ->
         OperationContract(returnType, constraints)
      }
   }

   private fun compileNullableExpression(
      expressionGroup: ExpressionGroupContext?,
      fieldCompiler: FieldCompiler?,
      activeScopes: List<Argument> = emptyList(),
      targetType: Type? = null
   ): Either<List<CompilationError>, Expression?> {
      return if (expressionGroup == null) {
         null.right()
      } else {
         compileExpression(expressionGroup, fieldCompiler, activeScopes, targetType)
      }
   }


   private fun compileExpression(
      expressionGroup: ExpressionGroupContext,
      fieldCompiler: FieldCompiler?,
      activeScopes: List<Argument> = emptyList(),
      targetType: Type? = null
   ): Either<List<CompilationError>, Expression> {
      val expressionCompiler = expressionCompiler(fieldCompiler, activeScopes)
      return expressionCompiler.compile(expressionGroup, targetType)
   }

   internal fun mapConstraints(
      expressionGroup: ExpressionGroupContext?,
      fieldCompiler: FieldCompiler?,
      activeScopes: List<Argument> = emptyList()
   ): Either<List<CompilationError>, List<Constraint>> {
      val expressionCompiler = expressionCompiler(fieldCompiler, activeScopes)
      return ExpressionConstraintBuilder.build(
         expressionGroup, expressionCompiler
      )
   }

   internal fun mapCollectionOptions(
      parameterConstraint: TaxiParser.ParameterConstraintContext?,
      fieldCompiler: FieldCompiler?,
      collectionType: Type,
      activeScopes: List<Argument> = emptyList()
   ): Either<List<CompilationError>, CollectionOptions> {
      val expressionCompiler = expressionCompiler(fieldCompiler, activeScopes)
      return CollectionOptionsCompiler(expressionCompiler).compile(parameterConstraint, collectionType)
   }

   private fun compilePolicies() {
      val policyCompiler = PolicyCompiler(this)
      this.tokens.unparsedPolicies
         .filterNot { (name, _, _) -> hasMissingTokenMarker(name) }
         .map { (name, namespace, token) ->
            runCatchingDeclarationErrorsEither(token, name) {
               policyCompiler.compilePolicy(name, namespace, token)
            }
         }.invertEitherList().flattenErrors()
         .mapLeft { this.errors.addAll(it) }
         .map { this.policies.addAll(it) }
   }

   fun typeResolver(namespace: Namespace): NamespaceQualifiedTypeResolver {
      return object : NamespaceQualifiedTypeResolver {
         override val namespace: String = namespace

         override fun resolve(context: TypeReferenceContext): Either<List<CompilationError>, Type> {
            return parseType(namespace, context)
         }

         override fun resolve(
            requestedTypeName: String,
            context: ParserRuleContext
         ): Either<List<CompilationError>, Type> {
            return resolveUserType(namespace, requestedTypeName, context)
         }
      }
   }


}

fun List<Either<List<CompilationError>, *>>.allValid(): Boolean {
   return this.all { it.isRight() }
}

fun <T> Either<List<CompilationError>, T>.collectErrors(errorCollection: MutableList<CompilationError>): Either<List<ReportedError>, T> {
   return this.mapLeft { errors ->
      errors.map { error ->
         errorCollection.add(error)
         ReportedError(error)
      }
   }
}

fun <T> Either<CompilationError, T>.collectError(errors: MutableList<CompilationError>): Either<ReportedError, T> {
   return this.mapLeft { error ->
      errors.add(error)
      ReportedError(error)
   }
}

fun <T : Any> List<Either<List<CompilationError>, T>>.reportAndRemoveErrorList(errorCollection: MutableList<CompilationError>): List<T> {
   return this.mapNotNull { item ->
      item.getOrElse { errors ->
         errorCollection.addAll(errors)
         null
      }
   }
}

fun <T : Any> List<Either<CompilationError, T>>.reportAndRemoveErrors(errorCollection: MutableList<CompilationError>): List<T> {
   return this.mapNotNull { it.reportIfCompilationError(errorCollection) }
}

private fun <T : Any> Either<CompilationError, T>.reportIfCompilationError(errorCollection: MutableList<CompilationError>): T? {
   return this.getOrElse { compilationError ->
      errorCollection.add(compilationError)
      null
   }
}

// Wrapper class to indicate that an underlying error has been captured, but handled
// This is primarily to stop us processing errors multiple times as they make their way
// up the stack
data class ReportedError(val error: CompilationError)

fun CompilationError.asList(): List<CompilationError> = listOf(this)

enum class SymbolKind {
   /**
    * A type or a model.  (Both are considered types from a symbol perspective)
    */
   TYPE,

   SERVICE,

   /**
    * Used where a token could reasonably be either type or function,
    * eg: a field declaration
    */
   TYPE_OR_FUNCTION,
   ANNOTATION,
   FUNCTION,
   INTENT,
   RELATIONSHIP;

   fun matches(token: ParserRuleContext): Boolean {
      return when (this) {
//         MATCH_ANYTHING -> true
         ANNOTATION -> {
            token is AnnotationTypeDeclarationContext
         }

         TYPE -> {
            when (token) {
               is AnnotationTypeDeclarationContext -> true
               is TypeDeclarationContext -> true
               is EnumDeclarationContext -> true
               is TypeAliasDeclarationContext -> true
               is ConceptDeclarationContext -> true
               is TypeReferenceContext -> true
               is FieldTypeDeclarationContext -> true
               else -> {
                  TODO("matches implementation not defined for token type ${token::class.simpleName}")
               }
            }
         }

         else -> {
            TODO("Matching on token type against symbol kind ${this.name} is not implemented.  Note - got passed a token of ${token::class.simpleName}")
         }
      }
   }

   fun matches(token: ImportableToken): Boolean {
      val isType = when {
         token is PrimitiveType -> true
         (token is UserType<*, *> && token !is AnnotationType) -> true
         token is SumType -> true
         else -> false
      }
      return when (this) {
//         MATCH_ANYTHING -> true
         TYPE -> isType
         FUNCTION -> token is Function
         TYPE_OR_FUNCTION -> isType || token is Function
         ANNOTATION -> token is AnnotationType
         SERVICE -> token is Service
         INTENT -> token is Intent
         RELATIONSHIP -> token is Relationship
      }
   }
}


/**
 * A list for errors (messages).
 * Won't add to the collection if the severity is disabled.
 *
 * Have done this so that didn't need to refactor all the call sites
 * An alternative implementation is to add everything, but filter on read.
 */
class DiagnosticMessageList(
   private val delegate: MutableList<CompilationError> = mutableListOf()
) : MutableList<CompilationError> by delegate {

   private fun isEnabled(error: CompilationError): Boolean =
      error.severity != Severity.DISABLED

   override fun add(element: CompilationError): Boolean {
      return if (isEnabled(element)) {
         delegate.add(element)
      } else {
         false
      }
   }

   override fun add(index: Int, element: CompilationError) {
      if (isEnabled(element)) {
         delegate.add(index, element)
      }
   }

   override fun addAll(elements: Collection<CompilationError>): Boolean {
      return delegate.addAll(elements.filter(::isEnabled))
   }

   override fun addAll(index: Int, elements: Collection<CompilationError>): Boolean {
      return delegate.addAll(index, elements.filter(::isEnabled))
   }
}
