package lang.taxi.lsp.completion.engine

import lang.taxi.TaxiDocument
import lang.taxi.lsp.CompilationResult
import lang.taxi.services.Operation
import lang.taxi.services.OperationScope
import lang.taxi.services.QueryOperation
import lang.taxi.services.Service
import lang.taxi.services.ServiceMember
import lang.taxi.services.Stream
import lang.taxi.types.PrimitiveType
import lang.taxi.types.QualifiedName
import lang.taxi.types.Type

/**
 * Abstracts WHERE query-authoring completions source their data from - the seam that lets query
 * completion be structured once, in OSS, while the data behind it stays pluggable.
 *
 * OSS ships [CompilationResultQueryCompletionDataSource], backed by the workspace's own
 * [CompilationResult] / [TaxiDocument] (with a last-successful-compilation fallback, mirroring
 * `CompilationResultTypeRepository`). Everything a plain-taxi user needs - services, operations,
 * streams - already lives in the compiled document.
 *
 * Orbital is the intended second implementation: it would back this with its **federated `Schema`**
 * (so completions reflect the deployed schema, not the half-typed query that currently fails to
 * compile) and its **query-engine graph search** for [discoverableModelsGivenFacts]. That lets
 * Orbital delete its ~600-line `QueryCodeCompletionProvider` and keep only a thin data-source
 * adapter. The interface is deliberately free of any lsp4j / engine types so Orbital's adapter only
 * has to map its `Schema` / `RemoteOperation` graph onto the taxi domain types below.
 *
 * Each method documents what Orbital would supply.
 */
interface QueryCompletionDataSource {

   /**
    * The services available to query or `call`.
    * - OSS: the compiled document's services (last-successful preferred, current doc as fallback).
    * - Orbital: `schema.services`, mapped to taxi [Service]s (e.g. via `schema.taxi.services`).
    */
   fun services(): List<Service>

   /**
    * Resolve a single service from the (possibly unqualified / still-being-typed) name written in a
    * query, e.g. the `FilmService` in `call FilmService::`. Returns null when it does not resolve to
    * a service - callers use that to decline (so a `Type::member` property reference is not mistaken
    * for a service call).
    * - OSS: matches against the compiled document by fully-qualified then short name.
    * - Orbital: resolves against its `Schema`.
    */
   fun service(name: String): Service?

   /**
    * The members callable as `Service::member` - operations, query operations, streams and tables.
    * These are the completion targets inside `using { Svc::<caret> }` (a `call` only offers
    * [writeOperations]).
    * - OSS: `service.members`.
    * - Orbital: the service's `RemoteOperation`s, mapped to taxi [ServiceMember]s.
    */
   fun callableMembers(service: Service): List<ServiceMember> = service.members

   /**
    * The read/write operations of a service.
    * - OSS: `service.operations`.
    * - Orbital: the service's non-query `RemoteOperation`s.
    */
   fun operations(service: Service): List<Operation> = service.operations

   /**
    * The write operations of a service - the only valid targets of a `call` statement (the compiler
    * rejects `call` on read operations, query operations, streams and tables).
    * - OSS / Orbital: [operations] filtered to [OperationScope.MUTATION].
    */
   fun writeOperations(service: Service): List<Operation> =
      operations(service).filter { it.scope == OperationScope.MUTATION }

   /**
    * The query operations of a service.
    * - OSS: `service.queryOperations`.
    * - Orbital: the service's `QueryOperation`s.
    */
   fun queryOperations(service: Service): List<QueryOperation> = service.queryOperations

   /**
    * The streaming operations of a service.
    * - OSS: `service.streams`.
    * - Orbital: the service's streaming `RemoteOperation`s.
    */
   fun streams(service: Service): List<Stream> = service.streams

   /**
    * The (non-primitive) model types returnable from the operations exposed across all services -
    * the candidate result types for a `find { <caret> }` body.
    * - OSS: the distinct, non-primitive return types of every service member.
    * - Orbital: `schema.queryAndTableOperations` / no-argument operations, filtered by query mode.
    */
   fun modelsReturnableFromOperations(): List<Type>

   /**
    * OPTIONAL / Orbital-only capability: the models discoverable from a set of provided fact types,
    * via graph search over the query engine (Orbital's `Algorithms.findAccessibleModels`). This is
    * the one capability plain taxi cannot compute, so the OSS default returns empty.
    * - Orbital: the reachable models given the `given { ... }` facts.
    */
   fun discoverableModelsGivenFacts(factTypeNames: List<QualifiedName>): List<Type> = emptyList()
}

/**
 * The OSS default [QueryCompletionDataSource]: reads services / operations / models straight from the
 * compiled [TaxiDocument]. It prefers the last **successful** compilation (stable while the user is
 * mid-query and the current parse is broken) but merges in anything only the current partial
 * compilation knows about, mirroring `CompilationResultTypeRepository`.
 *
 * [discoverableModelsGivenFacts] is intentionally left as the interface default (empty) - graph
 * discovery is Orbital's to provide.
 */
class CompilationResultQueryCompletionDataSource(
   private val compilationResult: CompilationResult,
   private val lastSuccessfulCompilation: CompilationResult?,
) : QueryCompletionDataSource {

   private val documents: List<TaxiDocument>
      // Last-successful first so its (stable) definitions win, then the current partial doc for
      // anything declared only mid-edit.
      get() = listOfNotNull(lastSuccessfulCompilation?.document, compilationResult.document)

   override fun services(): List<Service> =
      documents.flatMap { it.services }.distinctBy { it.qualifiedName }

   override fun service(name: String): Service? {
      val services = services()
      return services.firstOrNull { it.qualifiedName == name }
         ?: services.firstOrNull { it.qualifiedName.substringAfterLast('.') == name }
         ?: services.firstOrNull { it.qualifiedName.endsWith(name) }
   }

   override fun modelsReturnableFromOperations(): List<Type> =
      services()
         .flatMap { service -> service.members.map { it.returnType } }
         .filterNot { PrimitiveType.isPrimitiveType(it) }
         .distinctBy { it.qualifiedName }
}

/**
 * Builds a [QueryCompletionDataSource] for a single completion request. Injected into
 * [ProviderRegistryCompletionService] (via [LspServicesConfig] / the registry wiring) so downstream
 * consumers can swap in their own source - Orbital would return a `Schema`-backed implementation and
 * ignore the passed-in [CompilationResult]s.
 */
fun interface QueryCompletionDataSourceFactory {
   fun create(
      compilationResult: CompilationResult,
      lastSuccessfulCompilation: CompilationResult?
   ): QueryCompletionDataSource
}

/** The OSS default factory - a [CompilationResultQueryCompletionDataSource] per request. */
object DefaultQueryCompletionDataSourceFactory : QueryCompletionDataSourceFactory {
   override fun create(
      compilationResult: CompilationResult,
      lastSuccessfulCompilation: CompilationResult?
   ): QueryCompletionDataSource =
      CompilationResultQueryCompletionDataSource(compilationResult, lastSuccessfulCompilation)
}
