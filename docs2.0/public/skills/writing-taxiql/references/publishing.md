## Publishing Queries

**Impact: MEDIUM**

Wrapping TaxiQL queries in named `query {}` blocks and deploying them as persistent endpoints. Covers publishing as REST API endpoints (`@HttpOperation`), parameterised routes, POST with `@RequestBody`, and stream processor pipelines that continuously consume events (e.g. from Kafka) and optionally expose results as Server-Sent Events.

---

### 9.1 Publish named queries as HTTP endpoints

**Impact: HIGH (exposes query results as reusable REST API endpoints)**

Named queries can be published as HTTP endpoints by annotating them with `@HttpOperation`. This turns a TaxiQL query into a persistent, callable REST API endpoint served by Orbital.

##### Basic HTTP endpoint

```taxi
import taxi.http.HttpOperation

@HttpOperation(method = "GET", url = "/api/q/pending-orders")
query PendingOrders {
    find { Order[].filter((OrderStatus) -> OrderStatus == "PENDING") }
}
```

When deployed, this query is accessible via `GET /api/q/pending-orders` and returns the live results of the query.

##### Parameterized HTTP endpoint

Parameters declared in the query signature are bound from the HTTP request:

```taxi
import taxi.http.HttpOperation
import taxi.http.PathVariable

@HttpOperation(method = "GET", url = "/api/q/customers/{id}")
query GetCustomer(@PathVariable id: CustomerId) {
    find { Customer(CustomerId == id) }
}
```

The parameter `id` is extracted from the URL path and passed into the query.

##### POST endpoint with request body

Use `@RequestBody` to bind parameters from a POST request body:

```taxi
import taxi.http.HttpOperation
import taxi.http.RequestBody

@HttpOperation(method = "POST", url = "/api/q/submit")
query SubmitData(@RequestBody body: StockReport[]) {
    given { body }
    call InventoryService::updateStock
}
```

##### Streaming endpoint

Combine with `stream {}` to create a streaming (Server-Sent Events) endpoint:

```taxi
import taxi.http.HttpOperation

@HttpOperation(url = "/api/q/stock-events", method = "GET")
query StockEventStream {
    stream { StockUpdateEvent } as {
        productId: ProductId
        quantity: Quantity
        timestamp: EventTimestamp
    }[]
}
```

##### Key points

- Import `taxi.http.HttpOperation` to use the annotation
- The `url` and `method` parameters define the REST endpoint
- Query parameters map to URL path variables, query parameters, or request body fields
- Streaming queries publish as Server-Sent Events (SSE) streams
- These queries are persisted and run on every HTTP request, not pre-computed

##### Validation



```json
{
  "schema": "import taxi.http.HttpOperation\nimport taxi.http.RequestBody\n\nmodel Order {\n  id: OrderId inherits String\n  status: OrderStatus inherits String\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}",
  "query": "@HttpOperation(method = \"GET\", url = \"/api/q/orders\")\nquery PendingOrders {\n  find { Order[].filter((OrderStatus) -> OrderStatus == \"PENDING\") }\n}",
  "parameters": {},
  "stubs": [
    {"operationName": "getOrders", "response": "[{\"id\": \"O1\", \"status\": \"PENDING\"}, {\"id\": \"O2\", \"status\": \"SHIPPED\"}, {\"id\": \"O3\", \"status\": \"PENDING\"}]"}
  ],
  "expectedJson": "[{\"id\": \"O1\", \"status\": \"PENDING\"}, {\"id\": \"O3\", \"status\": \"PENDING\"}]"
}
```



```json
{
  "schema": "import taxi.http.HttpOperation\nimport taxi.http.RequestBody\n\ntype CustomerId inherits String\ntype CustomerName inherits String\n\nmodel Customer {\n  id: CustomerId\n  name: CustomerName\n}\nservice CustomerService {\n  operation getCustomer(CustomerId): Customer(...)\n}",
  "query": "@HttpOperation(method = \"GET\", url = \"/api/q/customers/{id}\")\nquery GetCustomer(id: CustomerId) {\n  find { Customer(CustomerId == id) }\n}",
  "parameters": {"id": "C001"},
  "stubs": [
    {"operationName": "getCustomer", "response": "{\"id\": \"C001\", \"name\": \"Alice\"}"}
  ],
  "expectedJson": "{\"id\": \"C001\", \"name\": \"Alice\"}"
}
```

---

### 9.2 Publish named queries as stream processors

**Impact: HIGH (enables real-time event processing with continuous data enrichment)**

Named queries using `stream {}` continuously process events as they arrive. They can be published as persistent stream processing pipelines by wrapping them in named queries and optionally annotating them with `@HttpOperation` to expose results as SSE streams.

IMPORTANT:
- Queries must be saved as a source file in the taxi project.
- They must be enabled once in the endpoints panel of Orbital before they are automatically enabled.
- Once they have been enabled once, they will stay activated until disabled, including during a restart

##### Basic stream query

```taxi
// Subscribe to all events of a type from available stream sources (Kafka, etc.)
query OrderEventProcessor {
    stream { OrderPlaced }
}
```

The engine looks for operations that return `Stream<OrderPlaced>` (e.g., a Kafka consumer) and processes each event.

##### Stream with projection and enrichment

Use `as {}[]` to transform and enrich each event:

```taxi
query EnrichedOrderStream {
    stream { OrderPlaced } as {
        orderId: OrderId
        customerName: CustomerName   // Enriched from CustomerService if available
        amount: OrderAmount
        region: DeliveryRegion
    }[]
}
```

The `[]` suffix is required for stream projections — it means "project each event individually".

##### Union streams

Use `|` to merge multiple event types into a single stream:

```taxi
query DeliveryEventStream {
    stream { FastShipDeliveryEvent | StandardShipDeliveryEvent } as {
        productId: ProductId
        quantity: DeliveredQuantity
        deliveryDate: DeliveryDate
    }[]
}
```

##### Expose stream as SSE endpoint

Combine with `@HttpOperation` to publish the stream as a Server-Sent Events (SSE) endpoint:

```taxi
import taxi.http.HttpOperation

@HttpOperation(url = "/api/q/orders/live", method = "GET")
query LiveOrderStream {
    stream { OrderPlaced } as {
        orderId: OrderId
        amount: OrderAmount
        status: OrderStatus
    }[]
}
```

Callers connect via `GET /api/q/orders/live` and receive a continuous SSE stream.

##### Stream + write (pipeline)

Use `call` to write enriched events to another system:

```taxi
query OrderToMongoProcessor {
    stream { OrderPlaced }
    call OrderStorageService::upsert
}
```

##### Key points

- `stream {}` continuously processes events; `find {}` queries once and returns
- The projection suffix `[]` is required: `as { ... }[]` — not `as { ... }`
- `|` merges multiple event types into one stream
- Enrichment via service calls works the same as in regular `find` queries
- Without `@HttpOperation`, the named query runs as a background pipeline

##### Validation



```json
{
  "schema": "import taxi.http.HttpOperation\n\ntype OrderId inherits String\ntype OrderStatus inherits String\ntype OrderAmount inherits Decimal\n\nmodel OrderPlaced {\n  id: OrderId\n  amount: OrderAmount\n  status: OrderStatus\n}\nservice OrderEventService {\n  @io.orbital.kafka.KafkaOperation(topic = \"orders\", offset = \"earliest\")\n  operation streamOrders(): Stream<OrderPlaced>\n}",
  "query": "query OrderStream {\n    stream { OrderPlaced }\n}",
  "parameters": {},
  "stubs": [
    {"operationName": "streamOrders", "response": "[{\"id\": \"O1\", \"amount\": 100.0, \"status\": \"PLACED\"}]"}
  ],
  "expectedJson": "{\"id\": \"O1\", \"amount\": 100.0, \"status\": \"PLACED\"}"
}
```



```json
{
  "schema": "import taxi.http.HttpOperation\n\ntype OrderId inherits String\ntype OrderStatus inherits String\ntype OrderAmount inherits Decimal\n\nmodel OrderPlaced {\n  id: OrderId\n  amount: OrderAmount\n  status: OrderStatus\n}\nservice OrderEventService {\n  @io.orbital.kafka.KafkaOperation(topic = \"orders\", offset = \"earliest\")\n  operation streamOrders(): Stream<OrderPlaced>\n}",
  "query": "@HttpOperation(method = \"GET\", url = \"/api/q/orders/stream\")\nquery EnrichedOrderStream {\n    stream { OrderPlaced } as {\n        orderId: OrderId\n        amount: OrderAmount\n        status: OrderStatus\n    }[]\n}",
  "parameters": {},
  "stubs": [
    {"operationName": "streamOrders", "response": "[{\"id\": \"O1\", \"amount\": 1500.0, \"status\": \"PLACED\"}]"}
  ],
  "expectedJson": "{\"orderId\": \"O1\", \"amount\": 1500.0, \"status\": \"PLACED\"}"
}
```

---
