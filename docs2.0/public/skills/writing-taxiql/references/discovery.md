## Data Discovery

**Impact: HIGH**

TaxiQL's signature capability: automatically calling services to populate fields not present in the source data. Covers how discovery works, how `@Id` restricts which operations are eligible, and `@FirstNotEmpty` for fallback behaviour. Understanding this unlocks cross-service data composition without manual orchestration.

---

### 4.1 TaxiQL automatically discovers and enriches data from related services

**Impact: HIGH (core feature that enables cross-service data composition without manual orchestration)**

When evaluating a projection, TaxiQL resolves values in this order:

1. **Source object** currently in scope
2. **Other data** already available in the query context
3. **Service calls** to fetch missing data

This means you can request types that aren't on the source model — TaxiQL will automatically find and call services to populate them.

##### How it works

```taxi
// Schema
model Purchase {
    customerId: CustomerId
    amount: Money
}
model Customer {
    @Id customerId: CustomerId
    name: CustomerName
}
service CustomerService {
    operation getCustomer(CustomerId): Customer
}
```

```taxi
// CustomerName is not on Purchase, but TaxiQL discovers it:
// 1. Purchase has CustomerId
// 2. CustomerService.getCustomer accepts CustomerId, returns Customer
// 3. Customer has CustomerName
// → TaxiQL calls getCustomer automatically
find { Purchase[] } as {
    amount: Money
    customerName: CustomerName  // Discovered via CustomerId → getCustomer
}[]
```

##### The @Id attribute

`@Id` marks a field as the **primary identifier** for a model. When a model has an `@Id` field, the query engine **restricts** discovery to only those operations that accept the `@Id` type as input.

This is a **restriction**, not a preference — operations that don't accept the `@Id` type are excluded entirely.

```taxi
model Trade {
    @Id id: TradeId
    traderName: TraderName
}
service TradeApi {
    operation getTradeById(TradeId): Trade         // ✅ Eligible — accepts @Id type
    operation getTradeByTicker(TradeTicker): Trade // Excluded — does not accept TradeId
}
```

This prevents the engine from calling semantically wrong operations — for example, calling `getTradeByTicker` to fetch a trader name, which would return data about a different trade entity.

See also: [discovery-id-based-lookup.md](./discovery-id-based-lookup.md) for detailed examples.

##### @FirstNotEmpty

Instructs TaxiQL to try other services if the primary source returns null:

```taxi
find { Person[] } as {
    name: PersonName
    @FirstNotEmpty
    email: EmailAddress  // If null from Person, try other services
}[]
```

##### Key principles

- Simply request the type you need in the projection — TaxiQL handles the orchestration
- When a model has `@Id`, only operations accepting that `@Id` type can be used to fetch it
- When a model has no `@Id`, any available input in scope can be used as an operation argument
- If multiple services could provide a value, TaxiQL chooses the shortest path
- Use `@FirstNotEmpty` for fallback behavior across multiple services
- Use `using {}` or `excluding {}` to control which services are considered

##### Discovery in expressions

Expressions can reference types not present on the source object:

```taxi
model Order {
    basePrice: Price
    customerId: CustomerId
}

// DiscountRate is not on Order — TaxiQL will call services to find it
find { Order[] } as {
    price: Price
    finalPrice: Decimal = Price * (1 - DiscountRate)
}[]
```

##### Validation

Note: The validation harness uses a fixed stub response for `getCustomer` since conditional response matching with discovery is currently under investigation (see `problems/discovery-conditional-responses.md`).



```json
{
  "schema": "model Purchase {\n    customerId: CustomerId inherits String\n    amount: Money inherits Decimal\n}\nmodel Customer {\n    @Id customerId: CustomerId\n    customerName: CustomerName inherits String\n}\nservice PurchaseService {\n    operation getPurchases(): Purchase[]\n}\nservice CustomerService {\n    operation getCustomer(CustomerId): Customer\n}",
  "query": "find { Purchase[] } as { amount: Money, customerName: CustomerName }[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getPurchases",
      "response": "[{\"customerId\": \"c1\", \"amount\": 100.0}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getCustomer",
      "response": "{\"customerId\": \"c1\", \"customerName\": \"Alice\"}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "{\"amount\": 100.0, \"customerName\": \"Alice\"}"
}
```



```json
{
  "schema": "model Order {\n  orderId: OrderId inherits String\n  customerId: CustomerId inherits String\n}\nmodel Customer {\n  @Id customerId: CustomerId\n  name: CustomerName inherits String\n  email: Email inherits String\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}\nservice CustomerService {\n  operation getCustomer(CustomerId): Customer\n}",
  "query": "find { Order[] } as {\n    orderId: OrderId\n    customerName: CustomerName\n    customerEmail: Email\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getOrders",
      "response": "[{\"orderId\": \"ord-001\", \"customerId\": \"cust-1\"}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getCustomer",
      "response": "{\"customerId\": \"cust-1\", \"name\": \"Alice Smith\", \"email\": \"alice@example.com\"}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "{\"orderId\": \"ord-001\", \"customerName\": \"Alice Smith\", \"customerEmail\": \"alice@example.com\"}"
}
```

---

### 4.2 Use @Id to restrict how a model can be looked up

**Impact: HIGH (prevents incorrect cross-entity data pollution)**

When a model declares an `@Id` field, TaxiQL uses it as a **strict constraint**: only operations that accept the `@Id` type as input are eligible to fetch that model during discovery.

Without `@Id`, any available input from the current scope can be used to call an operation returning that model — which can lead to wrong data being fetched.

##### The problem @Id solves

Consider a `TradeSummary` with both a `TraderId` and a `TradeTicker`. If you want to enrich with `TraderName` from a `Trade` model, two operations are available:

- `getTradeByTicker(TradeTicker): Trade` — looks up trade by market symbol
- `getTradeById(TraderId): Trade` — looks up trade by trader ID

Without `@Id`, the query engine might use `getTradeByTicker` to fetch a `Trade` and extract `TraderName` — but that `Trade` is a *different* entity (the latest trade with that ticker, not the trader's own record).

`@Id` tells the engine: **"only look up this model using its primary identifier"**.

##### Without @Id — any available input is usable

```taxi
model Trade {
    traderId: TraderId     // No @Id — any available input can be used
    traderName: TraderName
}
service TradeApi {
    operation getTradeByTicker(TradeTicker): Trade  // eligible
    operation getTradeById(TraderId): Trade          // also eligible
}
```

Either operation can be called to resolve `TraderName`. The engine picks the shortest path, which may not be the semantically correct one.

##### With @Id — only the identifier-accepting operation is eligible

```taxi
model Trade {
    @Id traderId: TraderId   // Restricts lookup to operations accepting TraderId
    traderName: TraderName
}
service TradeApi {
    operation getTradeByTicker(TradeTicker): Trade  // excluded — does not accept TraderId
    operation getTradeById(TraderId): Trade          // only eligible operation
}
```

Now `getTradeByTicker` is excluded from discovery when resolving `Trade`. Only `getTradeById` can be called.

##### Incorrect (no @Id — wrong operation may be called)

```taxi
// Trade has no @Id — getTradeByTicker could be used,
// which fetches a Trade by market symbol, not by trader identity.
model Trade {
    traderId: TraderId
    traderName: TraderName
}
service TradeApi {
    operation getTradeByTicker(TradeTicker): Trade
    operation getTradeById(TraderId): Trade
}
```

##### Correct (with @Id — only semantically correct operation used)

```taxi
// @Id ensures only getTradeById(TraderId) can be used to fetch Trade
model Trade {
    @Id traderId: TraderId
    traderName: TraderName
}
service TradeApi {
    operation getTradeByTicker(TradeTicker): Trade  // excluded from discovery
    operation getTradeById(TraderId): Trade          // the only eligible path
}
```

##### Key rules

- `@Id` restricts lookup to operations that accept the `@Id` type as input
- Without `@Id`, any available input in scope can be used as an operation argument
- Models without `@Id` are more flexible but can lead to semantically incorrect enrichment
- Only the top-level `@Id` on an entity is considered — nested `@Id` annotations are not evaluated for this purpose

##### Validation

**Example 1: Without @Id, any input can be used (getTradeByTicker works)**



```json
{
  "schema": "model TradeSummary {\n    traderId: TraderId inherits String\n    ticker: TradeTicker inherits String\n}\nmodel Trade {\n    traderId: TraderId\n    traderName: TraderName inherits String\n}\nservice TradeApi {\n    operation getTradeSummaries(): TradeSummary[]\n    operation getTradeByTicker(TradeTicker): Trade\n}",
  "query": "// Without @Id on Trade, any available input can be used\n// TradeTicker is available from TradeSummary, so getTradeByTicker is eligible\nfind { TradeSummary[] } as {\n    ticker: TradeTicker\n    traderName: TraderName\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getTradeSummaries",
      "response": "[{\"traderId\": \"t1\", \"ticker\": \"AAPL\"}, {\"traderId\": \"t2\", \"ticker\": \"GOOG\"}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getTradeByTicker",
      "response": "{\"traderId\": \"t1\", \"traderName\": \"Alice\"}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"ticker\": \"AAPL\", \"traderName\": \"Alice\"}, {\"ticker\": \"GOOG\", \"traderName\": \"Alice\"}]"
}
```

**Example 2: With @Id on Trade, only TraderId-accepting operations are used**



```json
{
  "schema": "model TradeSummary {\n    traderId: TraderId inherits String\n    ticker: TradeTicker inherits String\n}\nmodel Trade {\n    @Id traderId: TraderId\n    traderName: TraderName inherits String\n}\nservice TradeApi {\n    operation getTradeSummaries(): TradeSummary[]\n    operation getTradeByTicker(TradeTicker): Trade\n    operation getTradeById(TraderId): Trade\n}",
  "query": "// WITH @Id on Trade, only operations accepting TraderId can be used\n// getTradeByTicker is excluded (takes TradeTicker, not TraderId)\n// getTradeById is used (takes TraderId = the @Id)\nfind { TradeSummary[] } as {\n    ticker: TradeTicker\n    traderName: TraderName\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getTradeSummaries",
      "response": "[{\"traderId\": \"t1\", \"ticker\": \"AAPL\"}, {\"traderId\": \"t2\", \"ticker\": \"GOOG\"}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getTradeById",
      "response": "{\"traderId\": \"t1\", \"traderName\": \"Alice\"}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"ticker\": \"AAPL\", \"traderName\": \"Alice\"}, {\"ticker\": \"GOOG\", \"traderName\": \"Alice\"}]"
}
```

---
