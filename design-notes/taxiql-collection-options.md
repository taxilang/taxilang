Taxi Collection Options: Grammar, Compiler Rules, and Query Engine Behaviour
1. Summary

Taxi should support light-touch, database-like result shaping across all collection queries, not just SQL-backed queries. The initial feature set should support:

limiting result size;
offset-based pagination;
cursor-based pagination;
ordering;
uniqueness/deduplication by semantic value.

These features are not SQL features. They are collection-level requirements that the query planner may satisfy by pushing down to a provider, applying in the query engine, or rejecting when they cannot be satisfied safely.

The proposed syntax extends collection expressions with optional named collection arguments:

Person[](CountryCode == "GB", limit: 10, orderBy: DateOfBirth desc)

This keeps the syntax local to the collection being shaped and supports nested result shaping:

find { Person[](CountryCode == "GB", limit: 10, orderBy: PersonName asc) } as {
name: PersonName
transactions: Transaction[](limit: 20, orderBy: TransactionDate desc)
}[]

Collection arguments may contain:

at most one predicate expression;
zero or more named collection options.

Predicate expressions and named options are syntactically distinct:

Person[](Limit == 123, limit: 10)

Here:

Limit == 123

is a predicate expression.

limit: 10

is a collection option.

2. Goals
   2.1 Functional goals

Support result shaping for collections:

Person[](limit: 10)
Person[](offset: 20, limit: 10)
Person[](orderBy: DateOfBirth desc)
Person[](orderBy: [DateOfBirth desc, PersonName asc], limit: 10)
Person[](after: cursor, limit: 20)
Person[](uniqueBy: PersonId)

Support these options anywhere a collection expression appears:

find { Person[](limit: 10) }

find { Person[](limit: 100) } as {
name: PersonName
}[](limit: 10)

find { Person[](limit: 10) } as {
transactions: Transaction[](limit: 20, orderBy: TransactionDate desc)
}[]

Support parameterised option values:

query Foo(maxPeopleReturned: Int, maxResultSize: Int) {
find { Person[](limit: maxPeopleReturned) } as {
name: PersonName
}[](limit: maxResultSize)
}
2.2 Language design goals
Keep result shaping local to the collection being shaped.
Avoid SQL-only semantics.
Avoid trailing grammar sprawl such as arbitrary modifier keywords after every type declaration.
Preserve a syntactic distinction between predicates and collection options.
Allow the planner to decide whether options are pushed down or applied in the query engine.
Keep extension functions distinct from planner-level collection requirements.
2.3 Runtime goals

The query engine should distinguish:

Person[](limit: 10)

from:

Person[].take(10)

The first is a planner-level collection requirement.

The second is an engine-side transformation.

The planner may push the first down to a provider, apply it in the engine, or reject the plan. The second is explicitly applied by the query engine after the upstream expression has produced values.

3. Non-goals

This design does not cover:

aggregation;
grouping;
window functions;
joins;
ranking;
sampling;
full-text search relevance;
vector similarity;
semantic/LLM ranking;
“top per group”;
arbitrary SQL passthrough.

This is intentionally a small result-shaping feature set.

4. Proposed Syntax
   4.1 Basic form

A collection expression may include collection arguments:

Type[](collectionArguments?)

Examples:

Person[]
Person[](CountryCode == "GB")
Person[](limit: 10)
Person[](CountryCode == "GB", limit: 10)
Person[](CountryCode == "GB", limit: 10, orderBy: DateOfBirth desc)
4.2 Collection arguments

Collection arguments consist of:

optional predicate expression
followed by zero or more named options

Examples:

Person[](CountryCode == "GB", limit: 10)
Person[](limit: 10)
Person[](CountryCode == "GB")

The following should be invalid:

Person[](CountryCode == "GB", Status == "Active", limit: 10)

Instead, compound predicates must be written as a single expression:

Person[](CountryCode == "GB" && Status == "Active", limit: 10)
4.3 Named options

Named options use name: value syntax:

Person[](limit: 10)
Person[](offset: 20)
Person[](after: cursor)
Person[](before: cursor)
Person[](orderBy: DateOfBirth desc)
Person[](uniqueBy: PersonId)

This distinguishes options from predicates:

Person[](Limit == 123, limit: 10)
4.4 Option ordering

The predicate, if present, must appear before named options:

Person[](CountryCode == "GB", limit: 10)

This should be invalid:

Person[](limit: 10, CountryCode == "GB")

Named options themselves are unordered:

Person[](CountryCode == "GB", limit: 10, orderBy: DateOfBirth desc)

is equivalent to:

Person[](CountryCode == "GB", orderBy: DateOfBirth desc, limit: 10)
4.5 Multi-field ordering

Single-field ordering:

Person[](orderBy: DateOfBirth desc)

Multi-field ordering should use an explicit list to avoid comma ambiguity:

Person[](orderBy: [DateOfBirth desc, PersonName asc])

This should be invalid or discouraged:

Person[](orderBy: DateOfBirth desc, PersonName asc)

because the comma could mean either another ordering term or another collection argument.

4.6 Projection collection options

Collection options may also apply to projected arrays:

find { Person[](limit: 100) } as {
name: PersonName
}[](limit: 10)

This means:

resolve up to 100 Person values;
project them;
return up to 10 projected results.

This is not equivalent to:

find { Person[](limit: 10) } as {
name: PersonName
}[]

The location of the collection option determines the collection phase it applies to.

5. Initial Option Set
   5.1 limit
   Person[](limit: 10)
   Person[](limit: maxPeopleReturned)

Meaning:

Return no more than N items in this collection.

limit does not mean exactly N. If fewer values are available, fewer values may be returned.

Type:

Int

Rules:

Must be non-negative.
May be a literal, query argument, or expression resolvable before the collection is invoked.
May be pushed down to a provider if supported.
May be applied by the engine when safe.
On streams, may be applied as take(N).
5.2 offset
Person[](offset: 20, limit: 10)

Meaning:

Skip N items from this collection before returning results.

Type:

Int

Rules:

Must be non-negative.
Should warn if used without stable ordering.
May be pushed down if supported.
May be applied by the engine for finite or bounded collections.
Usually unsafe or meaningless on unbounded streams.
5.3 after / before
Person[](after: cursor, limit: 20)
Person[](before: cursor, limit: 20)

Meaning:

Request a page of results relative to an opaque cursor.

Type:

String

or a future semantic type:

Cursor

Rules:

after and before are mutually exclusive unless a future use case justifies both.
Should not be combined with offset.
Cursor value should be treated as opaque by Taxi.
Provider may satisfy directly.
Engine fallback is only possible if the engine owns or can interpret the cursor semantics.
5.4 orderBy
Person[](orderBy: DateOfBirth desc)
Person[](orderBy: [DateOfBirth desc, PersonName asc])

Meaning:

The collection should be ordered by the specified expression or expressions.

Rules:

Direction defaults to asc if omitted.
Supported directions: asc, desc.
Future support may include nulls first / nulls last.
Ordering expression must be valid in the relevant scope.
Provider may satisfy remotely if it can order by the requested expression.
Engine may apply residual ordering for finite or bounded collections.
Global ordering over unbounded streams is illegal unless a future windowing feature is present.
5.5 uniqueBy
Person[](uniqueBy: PersonId)
Person[](uniqueBy: [CountryCode, NationalInsuranceNumber])

Meaning:

The collection should contain at most one item for each unique key value.

Rules:

uniqueBy requires one or more expressions.
It is not the same as a generic .distinct() extension function.
Provider may satisfy remotely.
Engine fallback requires maintaining a set of seen keys.
Illegal for unbounded streams unless bounded by a window or other finite scope.
Semantics relative to orderBy and limit must be defined explicitly.

Initial recommended logical order:

predicate -> uniqueBy -> orderBy -> offset -> limit

This means:

Person[](uniqueBy: EmailAddress, limit: 10)

returns up to 10 unique persons by email address, not 10 persons that are later deduplicated down to fewer results.

6. Grammar Sketch

The actual grammar will depend on the existing Taxi parser, but conceptually:

collectionTypeExpression
: typeReference arrayMarker collectionArguments?
;

collectionArguments
: '(' collectionPredicate? collectionOptionTail? ')'
;

collectionPredicate
: expression
;

collectionOptionTail
: ',' collectionOption (',' collectionOption)*
| collectionOption (',' collectionOption)*
;

collectionOption
: optionName ':' optionValue
;

optionName
: 'limit'
| 'offset'
| 'after'
| 'before'
| 'orderBy'
| 'uniqueBy'
;

optionValue
: scalarExpression
| orderBySpec
| orderBySpecList
| expressionList
;

orderBySpec
: expression sortDirection? nullOrdering?
;

orderBySpecList
: '[' orderBySpec (',' orderBySpec)* ']'
;

sortDirection
: 'asc'
| 'desc'
;

nullOrdering
: 'nulls' ('first' | 'last')
;

A more implementation-friendly model may parse option values as raw typed subtrees and validate by option name later.

For example:

limit   -> Int expression
offset  -> Int expression
after   -> String/Cursor expression
before  -> String/Cursor expression
orderBy -> OrderBySpec | List<OrderBySpec>
uniqueBy -> Expression | List<Expression>
7. AST / Compiler Model

The current model should avoid treating all collection arguments as ordinary constraints.

Recommended model:

data class CollectionExpression(
val type: Type,
val predicate: Expression?,
val options: CollectionOptions,
val sourceLocation: SourceLocation?
)
data class CollectionOptions(
val limit: Expression? = null,
val offset: Expression? = null,
val after: Expression? = null,
val before: Expression? = null,
val orderBy: List<OrderByTerm> = emptyList(),
val uniqueBy: List<Expression> = emptyList()
)
data class OrderByTerm(
val expression: Expression,
val direction: SortDirection = SortDirection.ASC,
val nullOrdering: NullOrdering? = null
)

enum class SortDirection {
ASC,
DESC
}

enum class NullOrdering {
NULLS_FIRST,
NULLS_LAST
}

Avoid internal names such as:

constraints: List<Expression>

for the entire argument list.

Instead, distinguish:

predicate: Expression?
options: CollectionOptions

This preserves the semantic difference between:

CountryCode == "GB"

and:

limit: 10
8. Compiler Rules
   8.1 Predicate rules

A collection expression may contain at most one predicate expression:

Valid:

Person[](CountryCode == "GB")
Person[](CountryCode == "GB" && Status == "Active")
Person[](CountryCode == "GB", limit: 10)

Invalid:

Person[](CountryCode == "GB", Status == "Active")

unless existing Taxi semantics already allow comma-separated predicates. If they do, this design recommends deprecating that in favour of explicit boolean composition.

8.2 Predicate position

Predicate must appear before options.

Valid:

Person[](CountryCode == "GB", limit: 10)

Invalid:

Person[](limit: 10, CountryCode == "GB")
8.3 Option uniqueness

Each option may appear at most once.

Invalid:

Person[](limit: 10, limit: 20)
8.4 Option type checking

limit:

Int

offset:

Int

after / before:

String

or future:

Cursor

orderBy:

OrderByTerm | OrderByTerm[]

uniqueBy:

Expression | Expression[]
8.5 Negative values

The compiler should reject statically known negative values:

Person[](limit: -1)
Person[](offset: -10)

For dynamic expressions:

Person[](limit: maxPeopleReturned)

the runtime should validate that the value is non-negative before invocation.

8.6 Expression resolvability

Option values may be expressions, but they must be resolvable before the collection they configure is invoked.

Valid:

query Foo(maxPeopleReturned: Int) {
find { Person[](limit: maxPeopleReturned) }
}

Valid if PersonTransactionLimit is available from the outer Person scope before the nested Transaction[] collection is invoked:

find { Person[](limit: 10) } as {
transactions: Transaction[](limit: PersonTransactionLimit)
}[]

Invalid if the option references values produced by the same collection:

find { Person[](limit: PersonAge) }

Here PersonAge belongs to the Person values being fetched, so it cannot determine the limit for fetching those same values.

Rule:

A collection option expression may reference query arguments and enclosing-scope values, but may not reference values produced by the collection it configures.

8.7 Cursor and offset compatibility

This should be invalid:

Person[](after: cursor, offset: 20)

Cursor pagination and offset pagination should not be combined initially.

8.8 after and before compatibility

Initially, this should be invalid:

Person[](after: cursorA, before: cursorB)

unless there is a clear bounded-page use case.

8.9 Ordering and offset warnings

This should compile with a warning:

Person[](offset: 20, limit: 10)

Warning:

offset used without orderBy; result windows may not be stable.

This should also warn:

Person[](limit: 10)

if the provider or result source has no deterministic natural order and the user appears to rely on stable pagination.

8.10 Stream legality

Some options are illegal on unbounded streams.

Generally allowed:

TradeEvent[](limit: 10)

Meaning:

Take the first 10 events and complete.

Generally illegal:

TradeEvent[](orderBy: EventTime desc)
TradeEvent[](uniqueBy: TradeId)
TradeEvent[](offset: 10)

unless the stream is known to be bounded or a future windowing feature exists.

9. Query Engine Semantics
   9.1 Logical interpretation

Collection options are logical requirements on a collection.

They are not necessarily provider constraints and not necessarily engine operations.

Example:

Person[](CountryCode == "GB", orderBy: DateOfBirth desc, limit: 10)

Logical meaning:

Find Person values matching CountryCode == "GB".
Order the collection by DateOfBirth descending.
Return no more than 10 items.

The planner decides how to satisfy this.

9.2 Logical operator order

Initial recommended order:

predicate -> uniqueBy -> orderBy -> offset -> limit

This is important for correctness.

For example:

Person[](orderBy: DateOfBirth desc, limit: 10)

means:

order all matching persons by DateOfBirth desc
then take 10

It does not mean:

take any 10 persons
then order those 10
9.3 Pushdown and residual execution

Terminology note: the reference implementation (Orbital) adopted the names
**pushedDown** and **remaining** in place of this document's "remote" and
"residual" vocabulary. The concepts are identical - "pushedDown" is what the
data source handles, "remaining" is what the engine applies after fetching.

The planner should split collection requirements into:

remote requirements;
residual engine requirements;
illegal requirements.

Example:

Person[](CountryCode == "GB", orderBy: DateOfBirth desc, limit: 10)

If provider supports predicate, ordering, and limit:

Remote:
predicate: CountryCode == "GB"
orderBy: DateOfBirth desc
limit: 10

Residual:
none

If provider supports predicate only:

Remote:
predicate: CountryCode == "GB"

Residual:
orderBy: DateOfBirth desc
limit: 10

If provider supports predicate and limit but not ordering, the planner must not push down the semantic limit:

Remote:
predicate: CountryCode == "GB"

Residual:
orderBy: DateOfBirth desc
limit: 10

Pushing down limit without ordering would change semantics.

9.4 Semantic limit vs fetch/page size

The engine must distinguish:

semantic limit

from:

provider page size / fetch size

Given:

Person[](orderBy: DateOfBirth desc, limit: 10)

a provider page size of 10 is not equivalent to the semantic limit unless the provider also guarantees the requested ordering.

Incorrect plan:

Remote:
pageSize: 10

Residual:
orderBy: DateOfBirth desc

This fetches an arbitrary page of 10, then sorts it.

Correct plan:

Remote:
fetch all matching persons, or fetch pages until complete

Residual:
orderBy: DateOfBirth desc
limit: 10

Or reject if unsafe.

9.5 Residual engine operators

The query engine should support residual operators:

EngineLimit
EngineOffset
EngineOrderBy
EngineTopN
EngineUniqueBy
EngineCursorPage

Some are streaming-friendly:

Operator	Streaming?	Notes
limit	Yes	Can terminate upstream after N items.
offset	Yes	Drops first N items.
orderBy	No	Usually requires full materialisation.
orderBy + limit	Partially	Can use Top-N heap, but must inspect all input.
uniqueBy	Partially	Requires maintaining seen keys. Unsafe for unbounded streams.
after / before	Depends	Requires cursor interpretation.
9.6 Top-N optimisation

The engine should optimise:

orderBy + limit

into:

TopN(orderBy, limit)

This avoids fully sorting the input, but still requires seeing all candidate values unless the source is already ordered.

9.7 Cancellation

If remote source can provide ordering but not limit:

Remote:
orderBy: DateOfBirth desc

Residual:
limit: 10

The engine can apply take(10) and cancel upstream.

Since invokers return Flow, this should be efficient if invokers emit lazily and honour cancellation.

For eager REST invokers that fetch a complete response before emitting, this benefit may not apply.

10. Planner / Invoker API Changes
    10.1 Avoid a simple supportedModifiers API

Avoid:

fun supportedModifiers(queryExpression: QueryExpression): List<QueryModifier>

This is too binary and too syntactic.

It cannot express:

support only for certain order fields;
support only when limit and order are pushed together;
provider page size vs semantic limit;
stream legality;
residual engine fallback;
unsafe fallback;
cost warnings.
10.2 Recommended API

Add an assessment API to OperationInvocationPlanner:

interface OperationInvocationPlanner {
fun canSupport(
service: Service,
operation: RemoteOperation
): Boolean

fun assessRequirements(
service: Service,
operation: RemoteOperation,
parameters: List<Pair<Parameter, TypedInstance>>,
requirements: CollectionRequirements,
schema: Schema
): OperationInvocationAssessment
}

Example model:

data class OperationInvocationAssessment(
val canInvoke: Boolean,
val remoteRequirements: CollectionRequirements = CollectionRequirements.empty(),
val residualRequirements: CollectionRequirements = CollectionRequirements.empty(),
val illegalRequirements: List<IllegalRequirement> = emptyList(),
val warnings: List<QueryPlanningWarning> = emptyList(),
val cost: CostEstimate? = null,
val resultSemantics: ResultSemantics = ResultSemantics.Unknown
)
data class ResultSemantics(
val cardinalityKind: ResultCardinalityKind,
val naturalOrdering: List<OrderByTerm> = emptyList(),
val isGloballyOrdered: Boolean = false,
val isFinite: Boolean? = null,
val supportsContinuation: Boolean = false,
val supportsCancellation: Boolean = false
)
enum class ResultCardinalityKind {
Single,
FiniteCollection,
Page,
BoundedStream,
UnboundedStream,
Unknown
}
10.3 Invocation should receive remote requirements only

The invoker should receive only the requirements it is responsible for satisfying remotely.

For example:

suspend fun invoke(
service: Service,
operation: RemoteOperation,
parameters: List<Pair<Parameter, TypedInstance>>,
remoteRequirements: CollectionRequirements,
eventDispatcher: QueryContextEventDispatcher,
queryId: String,
queryOptions: QueryOptions
): Flow<Either<StreamErrorMessage, TypedInstance>>

The original requirements should be split before invocation:

original collection requirements
-> planner
-> remote requirements + residual requirements
-> invoke remote
-> apply residual engine operators

This avoids ambiguity where the invoker receives limit but does not know whether it is required to enforce it or merely use it as a hint.

10.4 Static capabilities vs contextual assessment

Longer term, the engine may benefit from two concepts:

fun capabilities(
service: Service,
operation: RemoteOperation,
schema: Schema
): OperationCapabilities

and:

fun assessRequirements(
service: Service,
operation: RemoteOperation,
parameters: List<Pair<Parameter, TypedInstance>>,
requirements: CollectionRequirements,
schema: Schema
): OperationInvocationAssessment

Static capabilities can be cached and used for tooling.

Contextual assessment is needed because support may depend on:

bound parameters;
selected operation;
requested predicate;
requested ordering field;
stream vs finite response;
known vs runtime option values;
schema mappings.
11. Safety Rules
    11.1 Do not push down limit below residual order

Given:

Person[](orderBy: DateOfBirth desc, limit: 10)

If provider cannot satisfy orderBy, then limit must not be pushed down as a semantic limit.

11.2 Do not push down limit below residual unique

Given:

Person[](uniqueBy: EmailAddress, limit: 10)

If provider cannot satisfy uniqueBy, then limit must not be pushed down before deduplication.

11.3 Reject global ordering on unbounded streams

Invalid unless future windowing exists:

TradeEvent[](orderBy: EventTime desc)
11.4 Reject unbounded uniqueness on streams

Invalid unless bounded:

TradeEvent[](uniqueBy: TradeId)
11.5 Allow limit on streams

Valid:

TradeEvent[](limit: 10)

This can be implemented as take(10).

11.6 Warn or reject unsafe residual materialisation

If a provider cannot satisfy ordering and the engine must sort an unknown or very large result set:

Person[](orderBy: DateOfBirth desc, limit: 10)

then the planner should either warn or reject, depending on query options.

Possible warning:

Provider cannot order by DateOfBirth. The query engine must inspect all matching Person values before applying limit.

Possible rejection:

Cannot safely satisfy orderBy DateOfBirth desc over an unbounded or unknown-size source.
12. Diagnostics
    12.1 Duplicate option
    Person[](limit: 10, limit: 20)

Diagnostic:

Collection option 'limit' is specified more than once.
12.2 Invalid option value type
Person[](limit: "ten")

Diagnostic:

Collection option 'limit' expects Int, but received String.
12.3 Predicate after options
Person[](limit: 10, CountryCode == "GB")

Diagnostic:

Predicate expression must appear before named collection options.
12.4 Multiple predicates
Person[](CountryCode == "GB", Status == "Active")

Diagnostic:

Collection arguments may contain at most one predicate expression. Use '&&' to combine predicates.

Suggested fix:

Person[](CountryCode == "GB" && Status == "Active")
12.5 Unstable offset
Person[](offset: 20, limit: 10)

Diagnostic:

offset used without orderBy; result windows may not be stable.
12.6 Illegal stream option
TradeEvent[](orderBy: EventTime desc)

Diagnostic:

Cannot apply global orderBy to an unbounded stream. Add a bounded window or use an engine-side streaming operator.
13. Examples
    13.1 Basic limit
    find { Person[](limit: 10) }
    13.2 Predicate plus limit
    find { Person[](CountryCode == "GB", limit: 10) }
    13.3 Parameterised limit
    query FindPeople(maxPeopleReturned: Int) {
    find { Person[](limit: maxPeopleReturned) }
    }
    13.4 Ordering plus limit
    find { Person[](CountryCode == "GB", orderBy: DateOfBirth desc, limit: 10) }
    13.5 Multi-field ordering
    find { Person[](
    CountryCode == "GB",
    orderBy: [DateOfBirth desc, PersonName asc],
    limit: 10
    ) }
    13.6 Nested collection shaping
    find { Person[](CountryCode == "GB", limit: 10, orderBy: PersonName asc) } as {
    name: PersonName
    transactions: Transaction[](limit: 20, orderBy: TransactionDate desc)
    }[]
    13.7 Source vs projection limit
    find { Person[](limit: 100) } as {
    name: PersonName
    dateOfBirth: DateOfBirth
    }[](limit: 10)
    13.8 Cursor pagination
    query FindPeople(cursor: String, pageSize: Int) {
    find { Person[](after: cursor, limit: pageSize, orderBy: PersonName asc) }
    }
    13.9 Unique by semantic identity
    find { Person[](uniqueBy: PersonId, orderBy: PersonName asc, limit: 50) }
14. Open Questions
    14.1 Option keyword names

Initial recommendation:

limit
offset
after
before
orderBy
uniqueBy

Open question: should orderBy be order or sort?

Recommendation: use orderBy, because it describes the requested result property rather than an execution operation.

14.2 Null ordering

Should v1 support:

Person[](orderBy: DateOfBirth desc nulls last)

Recommendation: defer unless needed. If added, attach null ordering to each order term.

14.3 Engine fallback policy

When provider cannot satisfy ordering/uniqueness remotely, should the engine:

always fall back when possible;
warn and fall back;
reject unless explicitly allowed;
use global query options?

Recommendation: allow safe fallbacks, reject clearly unsafe plans, and warn for expensive materialisation.

14.4 Provider capability declaration

How should providers declare support for limit, orderBy, etc.?

Possible options:

infer from operation parameters;
explicit annotations on operation parameters;
invoker-specific capability assessment;
schema-level capabilities.

Recommendation: start with invoker assessment, then later add declarative schema annotations for common provider patterns.

14.5 Exact cardinality

Should Taxi support “exactly N” results?

Example future syntax:

Person[](exactly: 10)

Recommendation: do not include in v1. limit should mean “at most N”.

14.6 Windowed stream operations

Should Taxi eventually support:

TradeEvent[](within: 5.minutes, uniqueBy: TradeId)

Recommendation: defer. This belongs with stream/window semantics, not basic collection result shaping.

15. Recommended Implementation Phases
    Phase 1: Syntax and AST
    Parse named collection options.
    Allow one predicate plus named options.
    Add AST model for CollectionOptions.
    Type-check option values.
    Support limit, offset, and orderBy.
    Phase 2: Engine residual operators
    Implement engine limit.
    Implement engine offset.
    Implement engine orderBy.
    Optimise orderBy + limit into TopN.
    Add safety checks for unbounded streams.
    Phase 3: Provider pushdown
    Add assessRequirements to OperationInvocationPlanner.
    Split requirements into remote and residual.
    Pass remote requirements to invokers.
    Preserve correctness rules around orderBy, uniqueBy, and limit.
    Phase 4: Cursor and uniqueness
    Add after / before.
    Add uniqueBy.
    Add cursor semantics to result envelopes where applicable.
    Reject unsupported cursor fallback.
    Phase 5: Tooling and diagnostics
    Add compiler diagnostics.
    Add query plan diagram support showing:
    remote requirements;
    residual engine operations;
    warnings;
    illegal options;
    pushdown status.
16. Final Recommendation

Adopt this syntax:

Type[](predicate?, optionName: optionValue, ...)

with examples:

Person[](CountryCode == "GB", limit: 10)
Person[](CountryCode == "GB", orderBy: DateOfBirth desc, limit: 10)
Person[](orderBy: [DateOfBirth desc, PersonName asc], limit: maxPeopleReturned)

Use this semantic model:

predicate: describes values that must match;
options: describe collection-level requirements;
planner: decides remote pushdown vs engine fallback;
extension functions: explicit engine-side transformations.

This gives Taxi compact syntax, nested result shaping, parameterised query options, and a clear path toward a more sophisticated query optimizer.
