## Query Basics

**Impact: CRITICAL**

Everything needed to write a valid TaxiQL query. Covers `find`, `given`, `::` type traversal, and the overall query structure. Start here — all other sections build on this foundation.

---

### 1.1 Basic query syntax with find and stream

**Impact: HIGH (foundation for all TaxiQL queries)**

TaxiQL queries use `find` to fetch data and `stream` to subscribe to event streams. The query engine automatically discovers which services to call based on the types you request.

##### Fetching data

```taxi
// Find all instances of a type
find { Person[] }

// Find a single instance with a server-side constraint
find { Person(FirstName == 'Alice') }

// Find multiple instances with a constraint
find { Person[](LastName == 'Smith') }

// Subscribe to a stream of events
stream { OrderEvent }
```

##### How the query engine works

When you write `find { Person[] }`, the query engine:

1. Looks at available services for operations that return `Person[]`
2. Calls the appropriate operation(s)
3. Returns the results

When you add a constraint like `find { Person(FirstName == 'Alice') }`, the engine:

1. Looks for operations whose output contract matches the constraint
2. Calls only operations that can satisfy the constraint
3. Returns the filtered result

##### Key syntax points

- `Type[]` fetches a collection; `Type` (without brackets) fetches a single instance
- Constraints go in parentheses after the type: `Type(Constraint == value)`
- For collections with constraints: `Type[](Constraint == value)`
- The braces `{}` around the discovery expression are required

##### Examples



```json
{
   "schema": "model Person {\n  firstName: FirstName inherits String\n  lastName: LastName inherits String\n  age: Age inherits Int\n}",
   "query": "given {\n  people: Person[] = [\n    { firstName: 'Alice', lastName: 'Smith', age: 30 },\n    { firstName: 'Bob', lastName: 'Jones', age: 25 }\n  ]\n}\nfind { Person[] }",
   "parameters": {},
   "stubs": [],
   "expectedJson": "[\n  { \"firstName\": \"Alice\", \"lastName\": \"Smith\", \"age\": 30 },\n  { \"firstName\": \"Bob\", \"lastName\": \"Jones\", \"age\": 25 }\n]"
}
```



```json
{
   "schema": "model Film {\n  id: FilmId inherits Int\n  title: Title inherits String\n}\nservice FilmService {\n  operation getFilms(): Film[]\n}",
   "query": "find { Film[] }",
   "parameters": {},
   "stubs": [{"operationName": "getFilms", "response": "[{\"id\": 1, \"title\": \"Inception\"}, {\"id\": 2, \"title\": \"Matrix\"}]"}],
   "expectedJson": "[{\"id\": 1, \"title\": \"Inception\"}, {\"id\": 2, \"title\": \"Matrix\"}]"
}
```

---

### 1.2 given provides data, it does not filter

**Impact: HIGH (misunderstanding given vs constraints is one of the most common query errors)**

`given` statements make data available to the query context. They do **not** filter results or constrain which operations are called. To actually constrain results, use constraints in `find {}` or `.filter()`.

**Incorrect (expecting given to filter results):**

```taxi
// ❌ given makes data AVAILABLE — does NOT filter
given { status: OrderStatus = 'PENDING' }
find { Order[] }
// ↑ May return orders of ANY status. OrderStatus is available
// for service calls that need it, but results are not filtered.
```

**Correct (using constraint or filter to restrict results):**

```taxi
// ✅ Constraint restricts which operations are called
given { status: OrderStatus = 'PENDING' }
find { Order[](OrderStatus == status) }
// ↑ Only returns pending orders

// ✅ Filter restricts results client-side
given {
    orders: Order[] = [
        { id: 'O1', status: 'PENDING', total: 100 },
        { id: 'O2', status: 'SHIPPED', total: 200 }
    ]
}
find { Order[].filter((OrderStatus) -> OrderStatus == 'PENDING') }
// ↑ Only returns pending orders
```

##### Providing data in given

```taxi
// Single value
given { email: EmailAddress = 'jimmy@demo.com' }
find { Customer }

// Object
given {
    customer: Customer = {
        firstName: 'Alice',
        lastName: 'Smith'
    }
}
find { Order[] }

// Array
given {
    friends: Friend[] = [
        { name: 'Jim', age: 20 },
        { name: 'Alice', age: 75 }
    ]
}
find { Friend[].filter((Age) -> Age > 30) }
```

##### Enum values in given

Enums can be provided by name, value, or reference:

```taxi
enum Country { NZ("NZD"), AU("AUD") }

given { codes: Country[] = ["NZD", "AUD"] }   // By value
given { codes: Country[] = ["NZ", "AU"] }      // By name
given { codes: Country[] = [Country.NZ, Country.AU] } // By reference
```

##### Examples



```json
{
   "schema": "model Order {\n  id: OrderId inherits String\n  status: OrderStatus inherits String\n  total: OrderTotal inherits Int\n}",
   "query": "given {\n  orders: Order[] = [\n    { id: 'O1', status: 'PENDING', total: 100 },\n    { id: 'O2', status: 'SHIPPED', total: 200 },\n    { id: 'O3', status: 'PENDING', total: 50 }\n  ]\n}\nfind { Order[] }",
   "parameters": {},
   "stubs": [],
   "expectedJson": "[\n  { \"id\": \"O1\", \"status\": \"PENDING\", \"total\": 100 },\n  { \"id\": \"O2\", \"status\": \"SHIPPED\", \"total\": 200 },\n  { \"id\": \"O3\", \"status\": \"PENDING\", \"total\": 50 }\n]"
}
```



```json
{
   "schema": "model Order {\n  id: OrderId inherits String\n  status: OrderStatus inherits String\n  total: OrderTotal inherits Int\n}",
   "query": "given {\n  orders: Order[] = [\n    { id: 'O1', status: 'PENDING', total: 100 },\n    { id: 'O2', status: 'SHIPPED', total: 200 },\n    { id: 'O3', status: 'PENDING', total: 50 }\n  ]\n}\nfind { Order[].filter((OrderStatus) -> OrderStatus == 'PENDING') }",
   "parameters": {},
   "stubs": [],
   "expectedJson": "[\n  { \"id\": \"O1\", \"status\": \"PENDING\", \"total\": 100 },\n  { \"id\": \"O3\", \"status\": \"PENDING\", \"total\": 50 }\n]"
}
```

---

### 1.3 Choose between given and find constraints to supply operation inputs

**Impact: HIGH (incorrect choice causes failed queries or missing results)**

There are three distinct ways to supply a value when querying for a type. Choosing the wrong
one is one of the most common causes of failed or incorrect queries.

| Approach | Syntax | When to use |
|---|---|---|
| `given` as operation input | `given { X = value } find { Type }` | The operation requires a parameter but has no output contract |
| Find with server-side constraint | `find { Type(X == value) }` | The operation declares an output contract matching the constraint |
| Client-side filter | `find { Type[].filter((X) -> X == value) }` | No operation exists that accepts X — filter after fetching all data |

---

##### Understanding operation contracts

The correct approach depends entirely on how the operation returning your target type is
declared in the schema. Before writing a query, **find the operation and read its signature**.

###### Case 1: Operation has no parameters

```taxi
service CategoryService {
    // No parameters — cannot accept any input at call time
    operation getCategories(): CategoryRecord[]
}
```

With a parameterless operation, the only way to filter is **client-side**:

```taxi
// ✅ Fetch all, then filter locally
find {
    CategoryRecord[].filter((RawCategoryString) -> RawCategoryString == "hoodies")
}
```

###### Case 2: Operation accepts a parameter (no output contract)

```taxi
service CategoryService {
    // Accepts a parameter, but no output contract declared
    operation getCategoryByName(name: RawCategoryString): CategoryRecord
}
```

The operation requires `RawCategoryString` to function. Supply it via `given` — the engine
sees `RawCategoryString` is available in context and passes it as the argument automatically:

```taxi
// ✅ given supplies the input; Orbital passes it to getCategoryByName
given { RawCategoryString = "hoodies" }
find { CategoryRecord }
```

**Incorrect** — a find constraint does not work here because the operation has no output
contract to match against:

```taxi
// ❌ Fails — no output contract on getCategoryByName means no operation
//    can satisfy this constraint
find { CategoryRecord(RawCategoryString == "hoodies") }
```

###### Case 3: Operation declares an output contract

```taxi
service CategoryService {
    // Output contract declared — engine can match the constraint
    operation getCategoryByName(
        @PathVariable name: RawCategoryString
    ): CategoryRecord(RawCategoryString == name)

    // Shorthand contract — equivalent to the above
    operation getCategoryByName(
        @PathVariable name: RawCategoryString
    ): CategoryRecord(...)
}
```

Now a find constraint is valid and preferred — it is pushed down to the service:

```taxi
// ✅ Constraint matched to operation contract — server-side filtering
find { CategoryRecord(RawCategoryString == "hoodies") }
```

---

##### Decision process

Before writing any query that requires a specific value, follow these steps:

1. Find the operation in the schema that returns the target type
2. Check whether it has parameters
3. Check whether it has an output contract (`(...)` shorthand or explicit `(X == param)`)

```
Operation signature                          → What to use
─────────────────────────────────────────────────────────────────
op getT(): T                                 → .filter()
op getT(X): T           (no contract)        → given { X = v } find { T }
op getT(X): T(...)      (shorthand contract) → find { T(X == v) }
op getT(X): T(X == x)   (explicit contract)  → find { T(X == v) }
```

---

##### Full comparison example

```taxi
// Schema
service ProductService {
    operation listProducts(): Product[]
    operation getProductBySku(sku: ProductSku): Product        // no contract
    operation findByCategory(cat: CategoryName): Product(...)  // shorthand contract
}
```

```taxi
// ❌ Wrong — listProducts has no parameters, constraint cannot be satisfied
find { Product(CategoryName == "electronics") }

// ✅ listProducts — fetch all and filter client-side
find { Product[].filter((CategoryName) -> CategoryName == "electronics") }

// ✅ getProductBySku — use given to supply the input
given { ProductSku = "ABC-123" }
find { Product }

// ✅ findByCategory — operation has a contract, use a constraint
find { Product(CategoryName == "electronics") }
```

---

##### Validation

⚠️ **Note for reviewer:** These examples require POST to `/api/validate` before this rule
moves to `review/`. Reproducer URLs to be filled in after validation.

**Example 1: given supplies input to a parameterised operation (no contract)**

```json
{
  "schema": "closed model CategoryRecord {\n  name: RawCategoryString inherits String\n  id: CategoryId inherits Int\n}\nservice CategoryService {\n  operation getCategoryByName(name: RawCategoryString): CategoryRecord\n}",
  "query": "given { RawCategoryString = \"hoodies\" }\nfind { CategoryRecord }",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getCategoryByName",
      "response": "{\"name\": \"hoodies\", \"id\": 42}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "{\"name\": \"hoodies\", \"id\": 42}"
}
```

**Example 2: client-side filter when operation has no parameters**

```json
{
  "schema": "closed model CategoryRecord {\n  name: RawCategoryString inherits String\n  id: CategoryId inherits Int\n}\nservice CategoryService {\n  operation getCategories(): CategoryRecord[]\n}",
  "query": "find {\n  CategoryRecord[].filter((RawCategoryString) -> RawCategoryString == \"hoodies\")\n}",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getCategories",
      "response": "[{\"name\": \"hoodies\", \"id\": 42}, {\"name\": \"t-shirts\", \"id\": 43}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"name\": \"hoodies\", \"id\": 42}]"
}
```

**Example 3: find constraint when operation declares a contract**

```json
{
  "schema": "closed model CategoryRecord {\n  name: RawCategoryString inherits String\n  id: CategoryId inherits Int\n}\nservice CategoryService {\n  operation getCategoryByName(@PathVariable name: RawCategoryString): CategoryRecord(...)\n}",
  "query": "find { CategoryRecord(RawCategoryString == \"hoodies\") }",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getCategoryByName",
      "response": "",
      "echoInput": false,
      "conditionalResponses": [
        {
          "inputs": [{"name": "name", "value": "hoodies"}],
          "response": {"body": "{\"name\": \"hoodies\", \"id\": 42}"}
        }
      ]
    }
  ],
  "expectedJson": "{\"name\": \"hoodies\", \"id\": 42}"
}
```

---

### 1.4 TaxiQL query structure quick reference

**Impact: HIGH (foundational reference for understanding overall query anatomy)**

A complete TaxiQL query can include these parts in order:

```
[query QueryName [(params)] {]
    [given { ... }]
    find { Type[](constraints) [.filter(...)] }
    [as { ... projection ... }[] | as NamedType[]]
    [call Service::writeOperation]
[}]
[using { ... } | excluding { ... }]
```

##### Parts breakdown

| Part | Required | Purpose |
|------|----------|---------|
| `query Name { }` | No | Wraps query in a reusable named query |
| `given { }` | No | Provides input data to the query context |
| `find { }` | Yes | Declares what types to find |
| Type constraints `(X == y)` | No | Server-side constraints — only works with matching operations |
| `.filter()` | No | Client-side filtering — always works |
| `as { }[]` | No | Transforms/enriches the result |
| `call Service::operation` | No | Executes a write operation |
| `using { }` / `excluding { }` | No | Controls which services are considered |

##### Common mistakes to avoid

| Mistake | Fix |
|---------|-----|
| `.filter()` outside `find {}` | Move `.filter()` inside the braces |
| Using server-side constraint without matching operation | Use `.filter()` instead, or verify the operation contract |
| `given` used to filter results | Add constraint to `find {}` or use `.filter()` |
| Expecting `A as B[]` to iterate | Split into `A as C[] as B[]` |
| Ambiguous type traversal returning null | Use array syntax, be more specific, or use field names |
| Missing `else` in `when` | Always include an `else` branch |
| Referencing field names in expression types | Expression types can only reference types, not field names |

##### Full example

```taxi
query AffordableInStockProducts {
    find {
        Product[]
            .filter((InStock) -> InStock == true)
            .filter((Price) -> Price < 50)
    } as {
        name: ProductName
        price: Price
        priceRange: String = when {
            Price < 10 -> "Budget"
            Price < 25 -> "Mid-range"
            else -> "Premium"
        }
    }[]
}
```

##### Minimal query

```taxi
// The simplest valid query
find { Customer[] }
```

##### Validation



```json
{
  "schema": "model Order {\n  id: OrderId inherits String\n  status: OrderStatus inherits String\n  total: OrderTotal inherits Decimal\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}",
  "query": "query PendingOrders {\n    find { Order[].filter((OrderStatus) -> OrderStatus == \"PENDING\") }\n}",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getOrders",
      "response": "[{\"id\": \"o1\", \"status\": \"PENDING\", \"total\": 100.0}, {\"id\": \"o2\", \"status\": \"SHIPPED\", \"total\": 200.0}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "{\"id\": \"o1\", \"status\": \"PENDING\", \"total\": 100.0}"
}
```



```json
{
  "schema": "model Product {\n  name: ProductName inherits String\n  price: Price inherits Decimal\n  inStock: InStock inherits Boolean\n}\nservice ProductService {\n  operation getProducts(): Product[]\n}",
  "query": "find {\n    Product[]\n        .filter((InStock) -> InStock == true)\n        .filter((Price) -> Price < 50)\n} as {\n    name: ProductName\n    price: Price\n    priceRange: String = when {\n        Price < 10 -> \"Budget\"\n        Price < 25 -> \"Mid-range\"\n        else -> \"Premium\"\n    }\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getProducts",
      "response": "[{\"name\": \"Apple\", \"price\": 1.50, \"inStock\": true}, {\"name\": \"Gold Watch\", \"price\": 500.0, \"inStock\": true}, {\"name\": \"Banana\", \"price\": 0.75, \"inStock\": false}, {\"name\": \"Gadget\", \"price\": 30.0, \"inStock\": true}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[\n  { \"name\": \"Apple\", \"price\": 1.50, \"priceRange\": \"Budget\" },\n  { \"name\": \"Gadget\", \"price\": 30.0, \"priceRange\": \"Premium\" }\n]"
}
```

---

### 1.5 Use :: for deep type traversal

**Impact: HIGH (enables decoupled, resilient data access across nested structures)**

The `::` operator performs **deep traversal** — it searches recursively through all nested levels to find a field of the given type. This is preferred over `.` (field name access) because it stays correct when schemas evolve.

##### Type traversal with ::

```taxi
// Schema
model Customer {
    address: Address
}
model Address {
    line1: AddressLine1 inherits String
    postcode: PostCode inherits String
}
```

```taxi
// Find AddressLine1 anywhere within Customer — searches all nesting levels
Customer::AddressLine1

// Chain traversals for more specificity
Customer::Address::PostCode
```

##### Property access with .

The `.` operator navigates by field name. Requires a named variable and exact structural knowledge:

```taxi
// Requires 'customer' to be a named variable in scope
customer.address.line1
```

##### Mixing approaches

You can combine `::` and `.` freely:

```taxi
customer.address::PostCode   // Navigate by field name, then by type
Customer::Address.line1      // Navigate by type, then by field name
```

##### Uniqueness rule

When using `::`, the result must resolve to exactly one field. If multiple fields match (e.g., multiple passengers each have a `PersonName`), the expression is **ambiguous** and returns `null`.

To resolve ambiguity:

1. **Request all instances as an array**: `PersonName[]`
2. **Be more specific with types**: `Customer::HomeAddress::AddressLine1`
3. **Use field names**: `customer.homeAddress.line1`
4. **Use collection functions**: `Address[].getAtIndex(0)::AddressLine1`

**Incorrect (ambiguous — returns null):**

```taxi
given {
    flight: FlightBooking = {
        passengers: [{ name: 'Jim' }, { name: 'Jill' }]
    }
}
find {
    // ❌ Returns null — PersonName is ambiguous (multiple passengers)
    passengerName: PersonName
}
```

**Correct (resolve ambiguity):**

```taxi
find {
    // ✅ Return all as an array
    allNames: PersonName[]

    // ✅ Navigate to a specific item
    firstName: flight.passengers.getAtIndex(0)::PersonName
}
```

##### Examples



```json
{
   "schema": "model Customer {\n  name: CustomerName inherits String\n  address: Address\n}\nmodel Address {\n  line1: AddressLine1 inherits String\n  postcode: PostCode inherits String\n}",
   "query": "given {\n  customer: Customer = {\n    name: 'Alice',\n    address: { line1: '123 Main St', postcode: '90210' }\n  }\n}\nfind {\n  name: CustomerName\n  postcode: PostCode\n}",
   "parameters": {},
   "stubs": [],
   "expectedJson": "{\n  \"name\": \"Alice\",\n  \"postcode\": \"90210\"\n}"
}
```



```json
{
   "schema": "model FlightBooking {\n  passengers: Passenger[]\n}\nmodel Passenger {\n  name: PersonName inherits String\n}",
   "query": "given {\n  flight: FlightBooking = {\n    passengers: [\n      { name: 'Jim' },\n      { name: 'Jill' }\n    ]\n  }\n}\nfind {\n  allNames: PersonName[]\n}",
   "parameters": {},
   "stubs": [],
   "expectedJson": "{\n  \"allNames\": [\"Jim\", \"Jill\"]\n}"
}
```

---
