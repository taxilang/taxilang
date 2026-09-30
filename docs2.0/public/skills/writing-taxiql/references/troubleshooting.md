## Troubleshooting

**Impact: HIGH**

Diagnosing unexpected `null` values — the most common symptom of a query problem. Covers the three root causes: ambiguous `::` traversal (multiple matches), missing service operations or stubs, and values excluded from projection scope. Includes a diagnostic checklist.

---

### 13.1 Troubleshoot unexpected null values in query output

**Impact: HIGH (null values are one of the most common issues — understanding the causes allows fast diagnosis and fixes)**

Unexpected nulls in TaxiQL query output typically fall into three categories:

1. **Ambiguous type traversal** — `::` matches more than one field
2. **Type not reachable** — no service can provide the requested type, or the service contract doesn't expose it
3. **Values excluded from scope** — a scope modification removed data that the projection needs

---

##### Cause 1: Ambiguous type traversal

When `::` traversal finds more than one field of the requested type, the result is `null` rather than an error.

**Example — ambiguous traversal:**

```taxi
model FlightBooking {
    passengers: Passenger[]
}
model Passenger {
    name: PersonName inherits String
}
```

```taxi
given {
    flight: FlightBooking = {
        passengers: [
            { name: "Jim" },
            { name: "Jill" }
        ]
    }
}
find {
    passengerName: PersonName   // ❌ null — multiple passengers each have PersonName
}
```

**Fixes:**

```taxi
find {
    // ✅ Return all as an array
    allNames: PersonName[]

    // ✅ Navigate by index to access a specific item
    firstName: flight.passengers.getAtIndex(0)::PersonName
}
```

**Diagnosis:** If a field returns null but the data is definitely present, check whether the type appears in multiple places in the model. Use `TypeName[]` to confirm — if you get results as an array, ambiguity was the cause.



```json
{
  "schema": "model FlightBooking {\n    passengers: Passenger[]\n}\nmodel Passenger {\n    name: PersonName inherits String\n}",
  "query": "given {\n    flight: FlightBooking = {\n        passengers: [\n            { name: \"Jim\" },\n            { name: \"Jill\" }\n        ]\n    }\n}\nfind {\n    passengerName: PersonName\n    allNames: PersonName[]\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\"passengerName\": null, \"allNames\": [\"Jim\", \"Jill\"]}"
}
```

---

##### Cause 2: Type not reachable (missing service or stub)

TaxiQL automatically calls services to populate fields not present in the source data. If no service operation returns the needed type — or the service exists but no matching stub is provided — the field will be null.

**Example — missing service stub causes null:**

```taxi
model Order {
    customerId: CustomerId inherits String
    amount: OrderAmount inherits Decimal
}
model Customer {
    @Id id: CustomerId
    name: CustomerName inherits String
}
service CustomerService {
    operation getCustomer(CustomerId): Customer
}
service OrderService {
    operation getOrders(): Order[]
}
```

```taxi
find { Order[] } as {
    amount: OrderAmount
    customerName: CustomerName   // ❌ null — getCustomer has no stub
}[]
```

**Fix — provide the stub:**

```taxi
// With getCustomer stubbed, discovery works and customerName is populated
find { Order[] } as {
    amount: OrderAmount
    customerName: CustomerName   // ✅ "Alice"
}[]
```

**Diagnosis checklist:**
- Does a service operation exist that returns the needed type?
- Does the service operation accept a parameter that can be derived from the current data (e.g., `CustomerId` is available from `Order`)?
- Is the service properly annotated with `@HttpOperation` or equivalent so TaxiQL can discover it?
- In tests/validation, is a stub provided for the operation?



```json
{
  "schema": "model Order {\n    customerId: CustomerId inherits String\n    amount: OrderAmount inherits Decimal\n}\nmodel Customer {\n    @Id id: CustomerId\n    name: CustomerName inherits String\n}\nservice CustomerService {\n    operation getCustomer(CustomerId): Customer\n}\nservice OrderService {\n    operation getOrders(): Order[]\n}",
  "query": "find { Order[] } as {\n    amount: OrderAmount\n    customerName: CustomerName\n}[]",
  "parameters": {},
  "stubs": [
    {"operationName": "getOrders", "response": "[{\"customerId\": \"C1\", \"amount\": 99.99}]"}
  ],
  "expectedJson": "{\"amount\": 99.99, \"customerName\": null}"
}
```



```json
{
   "schema": "model Order {\n    customerId: CustomerId inherits String\n    amount: OrderAmount inherits Decimal\n}\nmodel Customer {\n    @Id id: CustomerId\n    name: CustomerName inherits String\n}\nservice CustomerService {\n    operation getCustomer(CustomerId): Customer\n}\nservice OrderService {\n    operation getOrders(): Order[]\n}",
   "query": "find { Order[] } as {\n    amount: OrderAmount\n    customerName: CustomerName\n}[]",
   "parameters": {},
   "stubs": [
      {"operationName": "getOrders", "response": "[{\"customerId\": \"C1\", \"amount\": 99.99}]"},
      {"operationName": "getCustomer", "response": "{\"id\": \"C1\", \"name\": \"Alice\"}"}
   ],
   "expectedJson": "{\"amount\": 99.99, \"customerName\": \"Alice\"}"
}
```

---

##### Cause 3: Values excluded from scope

Projection scope controls which types are available during transformation. If you explicitly modify scope using `(Type) ->` syntax, types not included in the scope specification become unavailable.

```taxi
// Default: Film and all its fields are in scope
find { Film } as {
    title: Title         // ✅ From Film
    cast: Actor[]
}

// Scope modified: only Actor[] in scope — Film fields are now null
find { Film } as (Actor[]) -> {
    actorName: ActorName  // ✅ From Actor[]
    title: Title          // ❌ null — Film is not in scope
}[]

// Fix: include both Film and Actor[] in scope
find { Film } as (Film, Actor[]) -> {
    actorName: ActorName  // ✅ From Actor[]
    title: Title          // ✅ From Film
}[]
```

**Diagnosis:** If a field returns null after you added a scope modification (`(SomeType) ->`), check that all types you need are included in the scope declaration.

---

##### Quick diagnostic checklist

| Symptom | Check |
|---------|-------|
| Field is null but the data exists in the source | Is the type ambiguous? Try `TypeName[]` — if you get results, ambiguity was the cause |
| Field is null after calling a service | Is there a service operation that returns the needed type? Is `@Id` set correctly for the lookup key? |
| Field is null after modifying scope | Is the source type included in `(Type1, Type2) ->`? |
| All fields on an enrichment object are null | Check that the service stub response matches the schema (field names and types) |

---
