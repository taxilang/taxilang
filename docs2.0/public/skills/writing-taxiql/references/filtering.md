## Filtering

**Impact: HIGH**

Two filtering mechanisms — server-side constraints (in `find {}`) and client-side `.filter()` — with clear rules for choosing between them. Knowing which to use affects both correctness and performance.

---

### 3.1 Filter calls must be inside find {} braces

**Impact: HIGH (placing filter outside braces causes syntax errors)**

The `.filter()` call is part of the discovery expression and must be **inside** the `find {}` braces. Placing it outside is a syntax error.

**Incorrect (filter outside the braces):**

```taxi
// ❌ Syntax error — filter is outside find {}
find { Person[] }.filter((Age) -> Age < 20)
```

**Correct (filter inside the braces):**

```taxi
// ✅ Correct — filter is inside find {}
find {
    Person[].filter((Age) -> Age < 20)
}
```

##### Lambda parameters should use types

Prefer type-based access in lambda predicates — it stays correct even if fields are renamed:

```taxi
// ✅ Preferred: type-based — decoupled from field name
find {
    Order[].filter((OrderStatus) -> OrderStatus == 'pending')
}

// ⚠️ Less preferred: field-based — coupled to field name
find {
    Order[].filter((order:Order) -> order.status == 'pending')
}
```

##### Multiple conditions

Combine conditions with `&&` and `||`:

```taxi
find {
    Customer[].filter((Customer) ->
        Customer::FirstName == 'Jimmy' && Customer::Age > 21
    )
}
```

##### Chained filters

Multiple `.filter()` calls can be chained:

```taxi
find {
    Product[]
        .filter((InStock) -> InStock == true)
        .filter((Price) -> Price < 30)
}
```

##### Examples



```json
{
   "schema": "model Person {\n  name: PersonName inherits String\n  age: Age inherits Int\n}",
   "query": "given {\n  people: Person[] = [\n    { name: 'Alice', age: 30 },\n    { name: 'Bob', age: 15 },\n    { name: 'Charlie', age: 25 }\n  ]\n}\nfind {\n  Person[].filter((Age) -> Age >= 18)\n}",
   "parameters": {},
   "stubs": [],
   "expectedJson": "[\n  { \"name\": \"Alice\", \"age\": 30 },\n  { \"name\": \"Charlie\", \"age\": 25 }\n]"
}
```



```json
{
   "schema": "model Product {\n  name: ProductName inherits String\n  price: Price inherits Int\n  inStock: InStock inherits Boolean\n}",
   "query": "given {\n  products: Product[] = [\n    { name: 'Widget', price: 10, inStock: true },\n    { name: 'Gadget', price: 25, inStock: true },\n    { name: 'Doohickey', price: 5, inStock: false },\n    { name: 'Thingamajig', price: 15, inStock: true }\n  ]\n}\nfind {\n  Product[]\n    .filter((InStock) -> InStock == true)\n    .filter((Price) -> Price < 30)\n}",
   "parameters": {},
   "stubs": [],
   "expectedJson": "[\n  { \"name\": \"Widget\", \"price\": 10, \"inStock\": true },\n  { \"name\": \"Gadget\", \"price\": 25, \"inStock\": true },\n  { \"name\": \"Thingamajig\", \"price\": 15, \"inStock\": true }\n]"
}
```

---

### 3.2 Choose between server-side constraints and client-side filtering

**Impact: HIGH (wrong choice can cause missing results or unnecessary data transfer)**

There are two approaches to filtering in TaxiQL, and choosing the right one matters for correctness and performance.

##### Server-side constraints

Constraints in the `find {}` block control **which operations are called**. The engine only calls operations whose declared contract can satisfy the constraint.

```taxi
// Only calls operations that can filter by FirstName
find { Customer(FirstName == 'Jimmy') }

// Multiple constraints with &&
find { Customer[](FirstName == 'Jimmy' && Age > 30) }
```

**Important:** Server-side constraints only work if a matching operation exists in the schema:

```taxi
service CustomerService {
    // Explicit contract: declares which input maps to which output field
    operation findByName(
        @PathVariable first: FirstName,
        @PathVariable last: LastName
    ): Customer(FirstName == first && LastName == last)

    // Shorthand contract: (...) means "all inputs match on the returned object"
    // Equivalent to the explicit version above — the engine infers the mappings
    operation findByName(
        @PathVariable first: FirstName,
        @PathVariable last: LastName
    ): Customer(...)
}
```

If no operation matches the constraint, the query will fail or return no results.

##### Client-side filtering

Use `.filter()` when you want to fetch data first and then filter locally:

```taxi
// Fetch all customers, then filter locally
find { Customer[].filter((Age) -> Age > 21) }
```

##### How to choose

1. **Check the schema** for operations with matching output contracts
2. If a matching operation exists → use a **server-side constraint**: `find { Type(Constraint == value) }`
3. If no matching operation exists → use **client-side filtering**: `find { Type[].filter(...) }`
4. **Never assume** a server-side constraint will be satisfied — always verify against the schema

**Incorrect (assuming a server-side constraint works without verifying):**

```taxi
// ❌ If no operation declares it can filter by Age, this fails
find { Customer[](Age > 21) }
```

**Correct (using client-side filter when no matching operation exists):**

```taxi
// ✅ Fetches all customers, then filters locally
find { Customer[].filter((Age) -> Age > 21) }
```

##### Supported operators

| Symbol | Meaning |
|--------|---------|
| `==` | Equal to |
| `!=` | Not equal to |
| `>` | Greater than |
| `>=` | Greater than or equal to |
| `<` | Less than |
| `<=` | Less than or equal to |
| `&&` | Logical AND |
| `\|\|` | Logical OR |
| `in` | Contained within a list |
| `!in` | Not contained in a list |

##### Validation



```json
{
  "schema": "model Customer {\n  name: CustomerName inherits String\n  age: Age inherits Int\n}",
  "query": "given {\n    Customer[] = [\n        { name: \"Alice\", age: 25 },\n        { name: \"Bob\", age: 17 },\n        { name: \"Charlie\", age: 30 }\n    ]\n}\nfind { Customer[].filter((Age) -> Age > 21) }",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n   {\n      \"name\": \"Alice\",\n      \"age\": 25\n   },\n   {\n      \"name\": \"Charlie\",\n      \"age\": 30\n   }\n]"
}
```



```json
{
  "schema": "model Product {\n  name: ProductName inherits String\n  category: Category inherits String\n  price: Price inherits Decimal\n}",
  "query": "given {\n    Product[] = [\n        { name: \"Apple\", category: \"fruit\", price: 1.50 },\n        { name: \"Steak\", category: \"meat\", price: 15.00 },\n        { name: \"Banana\", category: \"fruit\", price: 0.75 },\n        { name: \"Salmon\", category: \"fish\", price: 20.00 }\n    ]\n}\nfind { Product[].filter((Category) -> Category == \"fruit\") }",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n   {\n      \"name\": \"Apple\",\n      \"category\": \"fruit\",\n      \"price\": 1.5\n   },\n   {\n      \"name\": \"Banana\",\n      \"category\": \"fruit\",\n      \"price\": 0.75\n   }\n]"
}
```



```json
{
  "schema": "model Customer {\n  name: CustomerName inherits String\n  age: Age inherits Int\n}\nservice CustomerService {\n  operation findByName(\n    @PathVariable name: CustomerName\n  ): Customer(...)\n}",
  "query": "find { Customer(CustomerName == 'Alice') }",
  "parameters": {},
  "stubs": [
    {"operationName": "findByName", "response": "{\"name\": \"Alice\", \"age\": 30}"}
  ],
  "expectedJson": "{\"name\": \"Alice\", \"age\": 30}"
}
```

---
