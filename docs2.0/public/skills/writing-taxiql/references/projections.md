## Projections

**Impact: CRITICAL**

How to reshape, rename, and transform query results using `as`. Covers anonymous and named projections, the spread operator, the critical `[]` suffix rule, scope variables, and the distinction between iteration and aggregation. These rules prevent the most common class of query mistakes.

---

### 2.1 Understand iteration vs transformation in projections

**Impact: HIGH (incorrect projection patterns produce wrong results or errors)**

The behavior of a projection depends entirely on the input and output types. This is one of the most important concepts for writing correct projections.

##### Rules

| Projection | Behavior | Description |
|------------|----------|-------------|
| `A[] as B[]` | **Iteration** | Each element of `A[]` is transformed into `B` individually |
| `A as B` | **Transformation** | Single `A` is converted to single `B` |
| `A[] as B` | **Aggregation** | Entire collection is reduced to a single result |
| `A as B[]` | **Transformation** | Single `A` is converted to `B[]` — does **not** iterate |

##### Common mistake: expecting A as B[] to iterate

```taxi
model FilmResponse {
    films: Film[]
}

// ❌ This does NOT iterate — FilmResponse is a single object
find { FilmResponse } as {
    title: Title
}[]

// ✅ Fix: split into two projections — first extract Film[], then iterate
find { FilmResponse } as Film[] as {
    title: Title
}[]
```

The fix works because:
1. `FilmResponse as Film[]` — transforms the response object into the film array
2. `Film[] as { title: Title }[]` — iterates over each film

##### Field-level projections follow the same rules

```taxi
find { Studio } as {
    name: StudioName

    // ❌ FilmResponse is an object, not an array — does not iterate
    films: FilmResponse as (films: Film[]) -> {
        title: Title
    }[]

    // ✅ Fix: explicitly project to Film[] first, then iterate
    films: FilmResponse as Film[] as {
        title: Title
    }[]
}
```

##### Examples



```json
{
   "schema": "model Film {\n  id: FilmId inherits Int\n  title: Title inherits String\n  year: YearReleased inherits Int\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}",
   "query": "find { Film[] } as {\n  title: Title\n  year: YearReleased\n}[]",
   "parameters": {},
   "stubs": [{"operationName": "getFilms", "response": "[{\"id\": 1, \"title\": \"Inception\", \"year\": 2010}, {\"id\": 2, \"title\": \"Matrix\", \"year\": 1999}]"}],
   "expectedJson": "[{\"title\": \"Inception\", \"year\": 2010}, {\"title\": \"Matrix\", \"year\": 1999}]"
}
```



```json
{
   "schema": "model Customer {\n  firstName: FirstName inherits String\n  lastName: LastName inherits String\n  age: Age inherits Int\n}",
   "query": "given {\n  customer: Customer = { firstName: 'Alice', lastName: 'Smith', age: 30 }\n}\nfind { Customer } as {\n  fullName: String = concat(FirstName, ' ', LastName)\n  age: Age\n}",
   "parameters": {},
   "stubs": [],
   "expectedJson": "{\"fullName\": \"Alice Smith\", \"age\": 30}"
}
```

---

### 2.2 Understand projection scopes

**Impact: MEDIUM (controls what data is visible during transformation)**

Scopes control what data is visible during a projection. The object being transformed is automatically in scope, but you can name it explicitly for field access.

##### Implicit scope

The object being transformed is automatically in scope:

```taxi
// Each Customer in the array is in scope for its projection
find { Customer[] } as {
    firstName: FirstName   // Resolved from current Customer
    lastName: LastName
}[]
```

##### Named scope variables

Explicitly name the item in scope for field-level access:

```taxi
find { Customer[] } as (customer: Customer) -> {
    upperName: String = upperCase(customer.name)
    city: City  // Still resolved from customer automatically
}[]
```

Use named scope when you need to access a field by name (`.fieldName`) rather than by type.

##### Critical mistake: `as (Type[]) ->` does NOT iterate

A common error is using a type array scope modifier expecting it to iterate over the collection:

```taxi
// ❌ WRONG — does NOT iterate over Actor[]
// This puts Actor[] in scope as an aggregate, but it does NOT yield one projection per actor
find { Film } as (Actor[]) -> {
    actorName: ActorName   // null — Actor is not individually iterated
}[]
```

If you want to iterate over a related collection, use chained projections:

```taxi
// ✅ Correct — chain projections to iterate
find { Film } as Actor[] as {
    actorName: ActorName   // Each Actor is in scope individually
}[]
```

See also: [projections-iterating-vs-transforming.md](../rules/projections-iterating-vs-transforming.md) for a full explanation of the iteration rules.

##### Validation



```json
{
  "schema": "model Customer {\n  name: CustomerName inherits String\n  email: Email inherits String\n}",
  "query": "given {\n    Customer[] = [\n        { name: \"Alice\", email: \"alice@example.com\" },\n        { name: \"Bob\", email: \"bob@example.com\" }\n    ]\n}\nfind { Customer[] } as {\n    name: CustomerName\n    email: Email\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n   {\n      \"name\": \"Alice\",\n      \"email\": \"alice@example.com\"\n   },\n   {\n      \"name\": \"Bob\",\n      \"email\": \"bob@example.com\"\n   }\n]"
}
```



```json
{
  "schema": "model Customer {\n  name: CustomerName inherits String\n  city: City inherits String\n}",
  "query": "given {\n    Customer[] = [\n        { name: \"Alice\", city: \"London\" },\n        { name: \"Bob\", city: \"Paris\" }\n    ]\n}\nfind { Customer[] } as (customer: Customer) -> {\n    upperName: String = upperCase(customer.name)\n    city: City\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n   {\n      \"upperName\": \"ALICE\",\n      \"city\": \"London\"\n   },\n   {\n      \"upperName\": \"BOB\",\n      \"city\": \"Paris\"\n   }\n]"
}
```

---

### 2.3 Use projections to reshape and transform data

**Impact: HIGH (projections are TaxiQL's primary mechanism for defining output structure)**

Projections use the `as` keyword to transform and reshape data. They define what fields to include, compute new values, and enrich data from other services.

##### Anonymous type projections

Define the target structure inline:

```taxi
find { Purchase[] } as {
    txn: TransactionId
    customerName: CustomerName
    total: OrderTotal
}[]
```

##### Named type projections

Project to an existing model definition:

```taxi
model CustomerTransaction {
    transactionId: TransactionId
    name: CustomerName
    price: Price
}

find { Purchase[] } as CustomerTransaction[]
```

##### Extending existing models

Add fields to an existing model without modifying it:

```taxi
find { Book[] } as BookDatabaseRecord {
    // All BookDatabaseRecord fields are included
    rottenTomatoesReview: RottenTomatoesReview  // Plus this extra field
}[]
```

##### Field shorthand

When a source field name matches what you want, the type is inferred:

```taxi
model Order {
    id: OrderId
    status: OrderStatus
    total: OrderTotal
}

find { Order[] } as {
    id        // Infers OrderId
    status    // Infers OrderStatus
    // total is excluded
}[]
```

##### Spread operator

Include all fields, optionally excluding specific ones:

```taxi
// Include all fields plus a new one
find { Order[] } as {
    tracking: TrackingNumber
    ...
}[]

// Include all except specific fields
find { Order[] } as {
    ... except { internalNotes, auditLog }
}[]
```

**Note:** The spread operator (`...`) must be the **last** entry in the field list.

##### Important: array brackets

When projecting a collection, the `[]` at the end of the projection is critical:

```taxi
// ✅ Correct — iterates over each Film
find { Film[] } as {
    title: Title
}[]

// ❌ Incorrect — aggregates instead of iterating (missing [])
find { Film[] } as {
    title: Title
}
```

##### Examples



```json
{
   "schema": "model Film {\n  id: FilmId inherits Int\n  title: Title inherits String\n  year: YearReleased inherits Int\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}",
   "query": "find { Film[] } as {\n  title: Title\n  year: YearReleased\n}[]",
   "parameters": {},
   "stubs": [{"operationName": "getFilms", "response": "[{\"id\": 1, \"title\": \"Inception\", \"year\": 2010}, {\"id\": 2, \"title\": \"Matrix\", \"year\": 1999}]"}],
   "expectedJson": "[{\"title\": \"Inception\", \"year\": 2010}, {\"title\": \"Matrix\", \"year\": 1999}]"
}
```



```json
{
   "schema": "model Film {\n  id: FilmId inherits Int\n  title: Title inherits String\n  year: YearReleased inherits Int\n}\nmodel FilmSummary {\n  title: Title\n  year: YearReleased\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}",
   "query": "find { Film[] } as FilmSummary[]",
   "parameters": {},
   "stubs": [{"operationName": "getFilms", "response": "[{\"id\": 1, \"title\": \"Inception\", \"year\": 2010}, {\"id\": 2, \"title\": \"Matrix\", \"year\": 1999}]"}],
   "expectedJson": "[{\"title\": \"Inception\", \"year\": 2010}, {\"title\": \"Matrix\", \"year\": 1999}]"
}
```



```json
{
   "schema": "model Film {\n  id: FilmId inherits Int\n  title: Title inherits String\n  year: YearReleased inherits Int\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}",
   "query": "find { Film[] } as {\n  ... except { id }\n}[]",
   "parameters": {},
   "stubs": [{"operationName": "getFilms", "response": "[{\"id\": 1, \"title\": \"Inception\", \"year\": 2010}, {\"id\": 2, \"title\": \"Matrix\", \"year\": 1999}]"}],
   "expectedJson": "[{\"title\": \"Inception\", \"year\": 2010}, {\"title\": \"Matrix\", \"year\": 1999}]"
}
```

---
