## Query Control

**Impact: LOW-MEDIUM**

Fine-grained control over which services and operations the query engine considers. `using {}` restricts to a specific set; `excluding {}` removes services from consideration. Also covers `@Cache` for cross-query caching of reference data, cache naming, TTL, and disabling caching on specific operations or models.

---

### 10.1 Use @Cache for cross-query caching

**Impact: MEDIUM (prevents redundant service calls across multiple query executions)**

By default, Orbital caches service calls **within a single query**. If the same operation is called with the same parameters more than once during a query (e.g., when enriching multiple rows), the second call uses the cached result.

Adding `@Cache` enables **cross-query caching** — responses survive beyond the current query and are reused by subsequent queries. This is useful for reference data that changes infrequently (customer profiles, product catalogs, exchange rates).

##### Default per-query caching (always on)

Without any annotation, Orbital automatically caches each operation call for the lifespan of the current query. The same operation with the same parameters will never be called twice within a single query execution.

```taxi
// No annotation needed — per-query caching is automatic
find { Order[] } as {
    orderId: OrderId
    customerName: CustomerName   // getCustomer(CustomerId) called once per unique CustomerId
}[]
```

##### @Cache: cross-query caching

Add `@Cache` to persist the cache beyond the current query:

```taxi
@Cache
find { Order[] } as {
    orderId: OrderId
    customerName: CustomerName   // Results survive across query executions
    customerTier: CustomerTier
}[]
```

##### Named caches for isolation

By default, all queries share the same cache. Use a name to isolate caches so population and invalidation are independent:

```taxi
@Cache("customerCache")
find { Order[] } as {
    orderId: OrderId
    customerName: CustomerName
}[]
```

##### Disabling caching on an operation or model

Use `CachePolicy.Disabled` to prevent caching of specific operations or models:

```taxi
import com.orbitalhq.caching.Cache

service PersonApi {
    // Responses from this operation are never cached
    @Cache(mode = CachePolicy.Disabled)
    operation getAccount(AccountId): AccountState
}
```

Or on a model, to prevent caching of all responses of that type:

```taxi
import com.orbitalhq.caching.Cache

@Cache(mode = CachePolicy.Disabled)
model AccountState {
    // ...
}
```

##### Cache TTL

The default TTL is 5 minutes. Override with `maxIdleSeconds`:

```taxi
import com.orbitalhq.caching.Cache

service PersonApi {
    // Evicted after 30 seconds of inactivity
    @Cache(maxIdleSeconds = 30)
    operation getAccount(AccountId): AccountState
}
```

##### External caches

For production use, configure an external cache (Hazelcast or Redis) and reference it by connection name:

```taxi
@Cache(connection = "myHazelcast")
find { Film[] } as {
    id: FilmId
    currentReviewScore: ReviewScore
}
```

##### Streams are never cached

Operations returning streams are excluded from caching.

##### Key points

- **Per-query caching is always on** — no annotation needed, same call with same parameters never executes twice in one query
- **`@Cache` enables cross-query persistence** — cache survives after the query completes
- **Named caches isolate populations** — useful when different queries manage different data independently
- **`CachePolicy.Disabled` prevents any caching** — use for frequently-changing data

Reference: [Orbital Caching Docs](https://docs.orbitalhq.com/docs/querying/caching)

##### Validation



```json
{
  "schema": "model Order {\n  orderId: OrderId inherits String\n  customerId: CustomerId inherits String\n}\nmodel CustomerProfile {\n  @Id customerId: CustomerId\n  name: CustomerName inherits String\n  tier: CustomerTier inherits String\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}\nservice CustomerService {\n  operation getCustomer(CustomerId): CustomerProfile\n}",
  "query": "@Cache\nfind { Order[] } as {\n    orderId: OrderId\n    customerName: CustomerName\n    customerTier: CustomerTier\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getOrders",
      "response": "[{\"orderId\": \"ord-1\", \"customerId\": \"cust-1\"}, {\"orderId\": \"ord-2\", \"customerId\": \"cust-1\"}, {\"orderId\": \"ord-3\", \"customerId\": \"cust-2\"}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getCustomer",
      "response": "{\"customerId\": \"cust-1\", \"name\": \"Acme Corp\", \"tier\": \"Gold\"}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"orderId\": \"ord-1\", \"customerName\": \"Acme Corp\", \"customerTier\": \"Gold\"}, {\"orderId\": \"ord-2\", \"customerName\": \"Acme Corp\", \"customerTier\": \"Gold\"}, {\"orderId\": \"ord-3\", \"customerName\": \"Acme Corp\", \"customerTier\": \"Gold\"}]"
}
```



```json
{
  "schema": "model Film {\n  id: FilmId inherits String\n  title: FilmTitle inherits String\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}",
  "query": "@Cache(\"filmCache\")\nfind { Film[] } as {\n    id: FilmId\n    title: FilmTitle\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getFilms",
      "response": "[{\"id\": \"f1\", \"title\": \"Inception\"}, {\"id\": \"f2\", \"title\": \"The Matrix\"}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"id\": \"f1\", \"title\": \"Inception\"}, {\"id\": \"f2\", \"title\": \"The Matrix\"}]"
}
```

---

### 10.2 Control which services the query engine uses

**Impact: MEDIUM (enables precise control over data sources for performance and correctness)**

Use `using` and `excluding` clauses to control which services and operations the query engine considers when resolving data.

##### Include specific services

```taxi
// Only use specific services/operations
find { Film[] }
using {
    FilmService::getFilms,    // Specific operation
    ReviewService             // Entire service
}
```

##### Exclude specific services

```taxi
// Exclude specific services/operations
find { Film[] }
excluding {
    ImdbApi,                      // Exclude entire service
    RottenTomatoes::getReviews    // Exclude specific operation
}
```

##### When to use

- **`using`**: When you know exactly which services should provide data. Useful for performance or when multiple services could respond.
- **`excluding`**: When you want most services but need to skip specific ones (e.g., a slow or deprecated service).

##### Syntax notes

- `using` and `excluding` go **after** the main query, outside the `find {}` block
- You can reference entire services (`ServiceName`) or specific operations (`ServiceName::operationName`)
- Multiple entries are comma-separated

##### Validation



```json
{
  "schema": "model Film {\n  id: FilmId inherits String\n  title: FilmTitle inherits String\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}\nservice ReviewService {\n  operation getReviews(): Review[]\n}",
  "query": "find { Film[] }\nusing {\n  FilmService::getFilms\n}",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getFilms",
      "response": "[{\"id\": \"f1\", \"title\": \"Inception\"}, {\"id\": \"f2\", \"title\": \"The Matrix\"}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"id\": \"f1\", \"title\": \"Inception\"}, {\"id\": \"f2\", \"title\": \"The Matrix\"}]"
}
```



```json
{
  "schema": "model Film {\n  id: FilmId inherits String\n  title: FilmTitle inherits String\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}\nservice ImdbApi {\n  operation searchFilms(): Film[]\n}",
  "query": "find { Film[] }\nexcluding {\n  ImdbApi\n}",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getFilms",
      "response": "[{\"id\": \"f1\", \"title\": \"Inception\"}, {\"id\": \"f2\", \"title\": \"The Matrix\"}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"id\": \"f1\", \"title\": \"Inception\"}, {\"id\": \"f2\", \"title\": \"The Matrix\"}]"
}
```

---
