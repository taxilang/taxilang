## Expressions

**Impact: HIGH**

Computing derived values in projections. Covers arithmetic and string expressions, `when` conditional blocks, reusable expression types defined in the schema, scoping rules for type-based vs variable-based access, date formatting with `@Format`, and using expression types as `::` traversal nodes. Apply these after mastering projections and discovery.

---

### 5.1 Use inline expressions to compute values in projections

**Impact: MEDIUM (enables derived fields and calculations without schema changes)**

Inline expressions compute values directly within a projection. They support arithmetic, string operations, and function calls.

##### Arithmetic expressions

```taxi
find { Flight[] } as {
    flightNumber: FlightNumber
    totalSeats: TotalSeats
    soldSeats: SoldSeats

    // Compute using type references (preferred when unambiguous)
    utilization: Decimal = (SoldSeats / TotalSeats) * 100

    // Compute using field references (with 'this') when types are ambiguous
    remainingSeats: Int = this.totalSeats - this.soldSeats
}[]
```

##### When to use `this.fieldName` vs type references

- **Type references** (e.g., `SoldSeats / TotalSeats`) — preferred when the type is unambiguous
- **`this.fieldName`** — required when the same type appears on multiple fields

```taxi
model Transfer {
    sourceAmount: Money
    targetAmount: Money
}

// Money is ambiguous — two fields have the same type
find { Transfer[] } as {
    difference: Decimal = this.sourceAmount - this.targetAmount
}[]
```

##### String expressions

```taxi
find { Person[] } as {
    fullName: String = concat(FirstName, ' ', LastName)
    upperName: String = FirstName.upperCase()
}[]
```

##### Expressions that trigger data discovery

Expressions can reference types not on the source object — TaxiQL discovers them:

```taxi
model Order {
    basePrice: Price
    customerId: CustomerId
}

// DiscountRate is not on Order — TaxiQL calls services to find it
find { Order[] } as {
    finalPrice: Decimal = Price * (1 - DiscountRate)
}[]
```

##### Validation



```json
{
  "schema": "model Product {\n  name: ProductName inherits String\n  price: Price inherits Decimal\n  quantity: Quantity inherits Int\n}",
  "query": "given {\n    Product[] = [\n        { name: \"Apple\", price: 1.50, quantity: 10 },\n        { name: \"Banana\", price: 0.75, quantity: 20 }\n    ]\n}\nfind { Product[] } as {\n    name: ProductName\n    price: Price\n    quantity: Quantity\n    totalValue: Decimal = Price * Quantity\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n   {\n      \"name\": \"Apple\",\n      \"price\": 1.5,\n      \"quantity\": 10,\n      \"totalValue\": 15.0\n   },\n   {\n      \"name\": \"Banana\",\n      \"price\": 0.75,\n      \"quantity\": 20,\n      \"totalValue\": 15.0\n   }\n]"
}
```



```json
{
  "schema": "model Person {\n  firstName: FirstName inherits String\n  lastName: LastName inherits String\n}",
  "query": "given {\n    Person[] = [\n        { firstName: \"John\", lastName: \"Doe\" },\n        { firstName: \"Jane\", lastName: \"Smith\" }\n    ]\n}\nfind { Person[] } as {\n    fullName: String = concat(FirstName, \" \", LastName)\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n   {\n      \"fullName\": \"John Doe\"\n   },\n   {\n      \"fullName\": \"Jane Smith\"\n   }\n]"
}
```

---

### 5.2 Format date and time values in projections

**Impact: MEDIUM (controls how dates appear in query output without changing underlying types)**

The `@Format` annotation controls how date, time, and instant values are serialized in query output. It can be applied inline on projection fields, on named type definitions in the schema, or both.

##### Inline `@Format` on projection fields

Apply `@Format` directly to a field in a projection to control its output format:

```taxi
find { Event[] } as {
    name: EventName
    @Format("dd/MM/yyyy HH:mm")
    displayTime: OccurredAt        // Formatted as "15/06/2024 10:30"

    @Format("yyyy-MM-dd'T'HH:mm:ssXXX")
    isoTime: OccurredAt            // Formatted as "2024-06-15T10:30:00Z"
}[]
```

The same source type (`OccurredAt`) can appear multiple times with different formats.

##### `@Format` on schema-defined types

Define a named formatted type in the schema, then cast to it using the `(FormattedType) BaseType` syntax:

```taxi
@Format("yyyy-MM-dd'T'HH:mm:ssXXX")
type FormattedInstant inherits Instant

given { timestamp: Instant = parseDate('2023-12-25T14:30:00Z') }
find {
    // Cast to FormattedInstant to apply its @Format
    asFormatted: (FormattedInstant) Instant
}
```

##### Inline format overrides schema-defined format

When a field has both an inline `@Format` and its type has a schema-defined `@Format`, the inline annotation wins:

```taxi
@Format("yyyy-MM-dd")
type DisplayDate inherits Date

given { d: Date = parseDate('2024-06-15') }
find {
    // Uses the schema format: "15/06/2024" → wait, type uses yyyy-MM-dd
    schemaFormatted: (DisplayDate) Date

    // Inline overrides schema format
    @Format("dd/MM/yyyy")
    inlineFormatted: (DisplayDate) Date   // Uses "dd/MM/yyyy" instead
}
```

##### Format pattern reference

| Pattern | Meaning | Example |
|---------|---------|---------|
| `yyyy` | 4-digit year | `2024` |
| `MM` | 2-digit month | `06` |
| `dd` | 2-digit day | `15` |
| `HH` | 24-hour hour | `14` |
| `hh` | 12-hour hour | `02` |
| `mm` | Minutes | `30` |
| `ss` | Seconds | `00` |
| `a` | AM/PM | `pm` |
| `z` | Timezone name | `UTC` |
| `XXX` | ISO timezone offset | `+00:00` or `Z` |

##### Validation



```json
{
  "schema": "",
  "query": "@Format(\"yyyy-MM-dd'T'HH:mm:ssXXX\")\ntype FormattedInstant inherits Instant\n\ngiven { timestamp: Instant = parseDate('2023-12-25T14:30:00Z')}\nfind {\n    @Format(\"yyyy-MM-dd'T'HH:mm:ssXXX\")\n    isoTimestamp : Instant,\n\n    @Format(\"dd/MM/yyyy hh:mm a z\")\n    readableTimestamp : Instant\n\n    withAFormattedType: (FormattedInstant) Instant\n\n    @Format(\"dd/MM/yyyy hh:mm a z\")\n    overridingFormattedType: (FormattedInstant) Instant\n}\n",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n   \"isoTimestamp\": \"2023-12-25T14:30:00Z\",\n   \"readableTimestamp\": \"25/12/2023 02:30 pm UTC\",\n   \"withAFormattedType\": \"2023-12-25T14:30:00Z\",\n   \"overridingFormattedType\": \"25/12/2023 02:30 pm UTC\"\n}"
}
```



```json
{
  "schema": "model Event {\n  name: EventName inherits String\n  occurredAt: OccurredAt inherits Instant\n}\nservice EventService {\n  operation getEvents(): Event[]\n}",
  "query": "find { Event[] } as {\n    name: EventName\n    @Format(\"dd/MM/yyyy HH:mm\")\n    displayTime: OccurredAt\n    @Format(\"yyyy-MM-dd'T'HH:mm:ssXXX\")\n    isoTime: OccurredAt\n}[]",
  "parameters": {},
  "stubs": [
    {"operationName": "getEvents", "response": "[{\"name\": \"Launch\", \"occurredAt\": \"2024-06-15T10:30:00Z\"}, {\"name\": \"Close\", \"occurredAt\": \"2024-12-01T09:00:00Z\"}]"}
  ],
  "expectedJson": "[{\"name\": \"Launch\", \"displayTime\": \"15/06/2024 10:30\", \"isoTime\": \"2024-06-15T10:30:00Z\"}, {\"name\": \"Close\", \"displayTime\": \"01/12/2024 09:00\", \"isoTime\": \"2024-12-01T09:00:00Z\"}]"
}
```

---

### 5.3 Use type-based access in expressions and lambdas, not field names

**Impact: HIGH (prevents breakage when schemas evolve, and aligns with Taxi's semantic-first design)**

In TaxiQL, data can be accessed by **type** or by **field name**. Type-based access resolves a value by finding a field of that type on the object being evaluated. It stays correct even if the field is renamed, moved, or the model is restructured.

This applies everywhere: projection expressions, lambda parameters in `.filter()`, `.map()`, `.single()`, and any other collection operation.

There are two dimensions to this rule:

1. **Lambda parameters** should be declared as a type (e.g., `(OrderStatus)`) rather than a named variable with field access (e.g., `(order:Order) -> order.status`).
2. **Projection expressions** should reference types directly (e.g., `SoldSeats / TotalSeats`) rather than using `this.fieldName` (e.g., `this.soldSeats / this.totalSeats`). Only use `this.fieldName` when the type is ambiguous — i.e., the same type appears on multiple fields.

**Incorrect (field-based access in lambda — coupled to field name):**

```taxi
find {
   Order[].filter((order:Order) -> order.status == 'pending')
}
```

**Correct (type-based access in lambda — decoupled, resilient to renames):**

```taxi
find {
   Order[].filter((OrderStatus) -> OrderStatus == 'pending')
}
```

**Incorrect (field-based access in projection — unnecessarily coupled):**

```taxi
find { Flight[] } as {
   flightNumber : FlightNumber
   utilization : Decimal = (this.soldSeats / this.totalSeats) * 100
}[]
```

**Correct (type-based access in projection — preferred when types are unambiguous):**

```taxi
find { Flight[] } as {
   flightNumber : FlightNumber
   utilization : Decimal = (SoldSeats / TotalSeats) * 100
}[]
```

**When `this.fieldName` IS appropriate (the same type appears on multiple fields):**

```taxi
model Transfer {
   sourceAmount: Money
   targetAmount: Money
}

// Money is ambiguous here — two fields have the same type.
// Use this.fieldName to disambiguate.
find { Transfer[] } as {
   difference: Decimal = this.sourceAmount - this.targetAmount
}[]
```

The same principle extends to `::` deep traversal inside lambdas. When the type you need is nested within the lambda parameter, use `::` to traverse into it rather than chaining field names:

**Incorrect (chained field names inside lambda):**

```taxi
find {
   Customer[].filter((c:Customer) -> c.account.status == 'active')
}
```

**Correct (type traversal inside lambda):**

```taxi
find {
   Customer[].filter((Customer) -> Customer::AccountStatus == 'active')
}
```

##### Examples


```json
{
   "schema": "model Customer {\n  name: CustomerName inherits String\n  status: AccountStatus inherits String\n}",
   "query": "given {\n    Customer[] = [\n        { name: 'Jimmy', status: 'active'},\n        { name: 'Jack', status: 'cancelled'},\n        { name: 'Mary', status: 'active'}\n    ]\n}\nfind { \n    Customer[].filter((AccountStatus) -> AccountStatus == 'active')\n}",
   "parameters": {},
   "stubs": [],
   "expectedJson": "[\n   {\n      \"name\": \"Jimmy\",\n      \"status\": \"active\"\n   },\n   {\n      \"name\": \"Mary\",\n      \"status\": \"active\"\n   }\n]"
}
```


```json
{
   "schema": "model Flight {\n  number: FlightNumber inherits String\n  seats: {\n    total: TotalSeats inherits Int\n    sold: SoldSeats inherits Int\n  }\n}\n\nservice FlightApi {\n  operation getFlights():Flight[]\n}",
   "query": "import taxi.stdlib.round\nfind { Flight[] } as {\n    number: FlightNumber\n    utilization: Decimal = round((SoldSeats / TotalSeats) * 100,2)\n}[]",
   "parameters": {},
   "stubs": [
      {
         "operationName": "getFlights",
         "response": "[\n    { \"number\": \"QF1\", \"seats\": { \"total\": 400, \"sold\": 290 }},\n    { \"number\": \"NZ3\", \"seats\": { \"total\": 600, \"sold\": 580 }}\n]\n"
      }
   ],
   "expectedJson": "[\n   {\n      \"number\": \"QF1\",\n      \"utilization\": 72.5\n   },\n   {\n      \"number\": \"NZ3\",\n      \"utilization\": 96.67\n   }\n]"
}

```

---

### 5.4 Understanding expression and projection scoping rules

**Impact: HIGH (prevents common errors from incorrect scope assumptions)**

TaxiQL has two ways to reference values in expressions: **type-based** and **variable-based**. Understanding which is available and when is critical for writing correct expressions.

---

##### Rule 1: Type-based access works everywhere

In any expression — whether inside an expression type definition or an inline projection expression — you can reference values by their **type name**. The query engine resolves the value by finding something in scope with that type.

```taxi
// Works in all scopes
find { Order[] } as {
    orderId: OrderId
    total: Decimal = BasePrice * Quantity   // types resolved from Order in scope
}[]
```

**This is the preferred approach** because it doesn't depend on how the projection is named.

---

##### Rule 2: `this.field` only works with a named scope variable

`this.field` and named variable access (`variable.field`) require the source object to be explicitly named in the projection scope. Without a named variable, `this` refers to the anonymous output type, which doesn't have the source fields.

**Incorrect (anonymous scope — `this.field` fails):**

```taxi
find { Order[] } as {
    total: Decimal = this.basePrice * this.quantity   // ERROR: basePrice not on anonymous type
}[]
```

**Correct (named scope variable):**

```taxi
find { Order[] } as (o: Order) -> {
    total: Decimal = o.basePrice * o.quantity   // Works: o refers to Order
}[]
```

**Also correct (type-based — no named variable needed):**

```taxi
find { Order[] } as {
    total: Decimal = BasePrice * Quantity   // Works in any scope
}[]
```

---

##### Rule 3: Expression types should declare explicit inputs

When defining expression types in the schema, declare explicit inputs. This improves documentation, makes the expression self-contained, and creates a clear scope boundary for evaluation.

**Without explicit inputs (implicit discovery):**

```taxi
type RemainingSeats inherits Int = TotalSeats - SoldSeats
```

**Preferred: with explicit inputs:**

```taxi
// Inputs are explicit — clear what data the expression needs
type RemainingSeats inherits Int = (total: TotalSeats, sold: SoldSeats) -> total - sold
```

Both forms work. The explicit form is clearer about dependencies and avoids ambiguity when the same type appears multiple times in a complex model.

---

##### Rule 4: Named scopes enable access to outer context in nested projections

When an inner projection needs data from the outer scope (e.g., a parent field), use named scope variables at the outer level.

```taxi
find { Customer[] } as (customer: Customer) -> {
    name: CustomerName
    orders: Order[] as (order: Order) -> {
        orderId: OrderId
        amount: Amount
        // Inner scope can access outer scope variable
        customerTier: CustomerTier = customer.tier
    }[]
}[]
```

Without the named `customer` variable at the outer level, the inner scope cannot reference the parent customer's fields.

---

##### Rule 5: Type resolution in expression types uses discovery

Expression types that reference types not on the source model will trigger data discovery. The query engine will call services to resolve the missing types:

```taxi
type TaxAmount inherits Decimal = (p: Price, r: TaxRate) -> p * r
type PriceWithTax inherits Decimal = (p: Price, t: TaxAmount) -> p + t
```

If `TaxRate` isn't on the source model, the engine will look for a service that can provide it.

---

##### Validation

**Example 1: Type-based access in anonymous scope**



```json
{
  "schema": "model Order {\n  orderId: OrderId inherits String\n  basePrice: BasePrice inherits Decimal\n  quantity: Quantity inherits Int\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}",
  "query": "find { Order[] } as {\n  orderId: OrderId\n  // Type-based access works in any scope\n  total: Decimal = BasePrice * Quantity\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getOrders",
      "response": "[{\"orderId\": \"ord-1\", \"basePrice\": 25.0, \"quantity\": 4}, {\"orderId\": \"ord-2\", \"basePrice\": 10.0, \"quantity\": 3}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"orderId\": \"ord-1\", \"total\": 100.0}, {\"orderId\": \"ord-2\", \"total\": 30.0}]"
}
```

**Example 2: Named scope variable for field access**



```json
{
  "schema": "model Flight {\n  flightNumber: FlightNumber inherits String\n  totalSeats: TotalSeats inherits Int\n  soldSeats: SoldSeats inherits Int\n}\nservice FlightService {\n  operation getFlights(): Flight[]\n}",
  "query": "find { Flight[] } as (f: Flight) -> {\n  number: FlightNumber\n  remaining: Int = f.totalSeats - f.soldSeats\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getFlights",
      "response": "[{\"flightNumber\": \"QF1\", \"totalSeats\": 400, \"soldSeats\": 290}, {\"flightNumber\": \"NZ3\", \"totalSeats\": 600, \"soldSeats\": 580}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"number\": \"QF1\", \"remaining\": 110}, {\"number\": \"NZ3\", \"remaining\": 20}]"
}
```

**Example 3: Expression type with explicit input declarations**



```json
{
  "schema": "model Flight {\n  flightNumber: FlightNumber inherits String\n  totalSeats: TotalSeats inherits Int\n  soldSeats: SoldSeats inherits Int\n}\ntype RemainingSeats inherits Int = (total: TotalSeats, sold: SoldSeats) -> total - sold\ntype UtilizationRate inherits Decimal = (sold: SoldSeats, total: TotalSeats) -> sold / total\nservice FlightService {\n  operation getFlights(): Flight[]\n}",
  "query": "find { Flight[] } as {\n  flightNumber: FlightNumber\n  remaining: RemainingSeats\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getFlights",
      "response": "[{\"flightNumber\": \"QF1\", \"totalSeats\": 200, \"soldSeats\": 150}, {\"flightNumber\": \"BA7\", \"totalSeats\": 300, \"soldSeats\": 300}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"flightNumber\": \"QF1\", \"remaining\": 50}, {\"flightNumber\": \"BA7\", \"remaining\": 0}]"
}
```

**Example 4: Nested scope — inner projection accesses outer scope variable**



```json
{
  "schema": "model Customer {\n  customerId: CustomerId inherits String\n  name: CustomerName inherits String\n  tier: CustomerTier inherits String\n}\nmodel Order {\n  orderId: OrderId inherits String\n  customerId: CustomerId\n  amount: Amount inherits Decimal\n}\nservice CustomerService {\n  operation getCustomers(): Customer[]\n}\nservice OrderService {\n  operation getOrdersForCustomer(CustomerId): Order[]\n}",
  "query": "find { Customer[] } as (customer: Customer) -> {\n  name: CustomerName\n  tier: CustomerTier\n  orders: Order[] as (order: Order) -> {\n    orderId: OrderId\n    amount: Amount\n    // inner scope accessing outer scope variable\n    customerTierForOrder: CustomerTier = customer.tier\n  }[]\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getCustomers",
      "response": "[{\"customerId\": \"c1\", \"name\": \"Alice\", \"tier\": \"Gold\"}, {\"customerId\": \"c2\", \"name\": \"Bob\", \"tier\": \"Silver\"}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getOrdersForCustomer",
      "response": "[{\"orderId\": \"ord-1\", \"customerId\": \"c1\", \"amount\": 100.0}, {\"orderId\": \"ord-2\", \"customerId\": \"c1\", \"amount\": 200.0}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"name\": \"Alice\", \"tier\": \"Gold\", \"orders\": [{\"orderId\": \"ord-1\", \"amount\": 100.0, \"customerTierForOrder\": \"Gold\"}, {\"orderId\": \"ord-2\", \"amount\": 200.0, \"customerTierForOrder\": \"Gold\"}]}, {\"name\": \"Bob\", \"tier\": \"Silver\", \"orders\": [{\"orderId\": \"ord-1\", \"amount\": 100.0, \"customerTierForOrder\": \"Silver\"}, {\"orderId\": \"ord-2\", \"amount\": 200.0, \"customerTierForOrder\": \"Silver\"}]}]"
}
```

**Example 5: Composing expression types with explicit inputs**



```json
{
  "schema": "model Product {\n  name: ProductName inherits String\n  price: Price inherits Decimal\n  taxRate: TaxRate inherits Decimal\n}\ntype TaxAmount inherits Decimal = (p: Price, r: TaxRate) -> p * r\ntype PriceWithTax inherits Decimal = (p: Price, t: TaxAmount) -> p + t\nservice ProductService {\n  operation getProducts(): Product[]\n}",
  "query": "find { Product[] } as {\n  name: ProductName\n  price: Price\n  tax: TaxAmount\n  total: PriceWithTax\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getProducts",
      "response": "[{\"name\": \"Widget\", \"price\": 100.0, \"taxRate\": 0.1}, {\"name\": \"Gadget\", \"price\": 200.0, \"taxRate\": 0.2}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"name\": \"Widget\", \"price\": 100.0, \"tax\": 10.0, \"total\": 110.0}, {\"name\": \"Gadget\", \"price\": 200.0, \"tax\": 40.0, \"total\": 240.0}]"
}
```

##### Problems

**`this.field` in anonymous projection scope**

Using `this.field` in an anonymous projection (without a named scope variable) results in a compile error. `this` refers to the anonymous output type, which does not have the source fields.

Expected: `this.basePrice * this.quantity` to resolve fields from the source `Order` in scope.

Actual: Error — `Field basePrice does not exist on type AnonymousType...`

The fix is to either:
- Use type-based access (`BasePrice * Quantity`)
- Declare a named scope variable (`as (o: Order) -> { total: Decimal = o.basePrice * o.quantity }`)



```json
{
  "schema": "model Order {\n  orderId: OrderId inherits String\n  basePrice: BasePrice inherits Decimal\n  quantity: Quantity inherits Int\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}",
  "query": "find { Order[] } as {\n  orderId: OrderId\n  // this. fails in anonymous scope - there is no named variable\n  total: Decimal = this.basePrice * this.quantity\n}[]",
  "parameters": {},
  "stubs": [{"operationName": "getOrders", "response": "[{\"orderId\": \"ord-1\", \"basePrice\": 25.0, \"quantity\": 4}]", "echoInput": false, "conditionalResponses": []}],
  "expectedJson": "[{\"orderId\": \"ord-1\", \"total\": 100.0}]"
}
```

Error: `Field basePrice does not exist on type AnonymousType...`

---

### 5.5 Use expression types as traversal nodes with ::

**Impact: MEDIUM (enables readable, reusable paths through related data using named semantic types)**

Expression types can serve as traversal nodes in `::` chains. Because expression types are themselves types, they can be used wherever a type is expected — including as an intermediate node in a `::` traversal.

This allows you to express paths like "the email of the primary contact" as a single reusable named type.

##### Chaining :: through an expression type

Define an expression type, then chain `::` to reach a field on the result:

```taxi
type PrimaryContact inherits Contact =
    (contacts: Contact[]) -> contacts.single((IsPrimary) -> IsPrimary == true)

// Chain :: to navigate to a field on PrimaryContact
type PrimaryEmail inherits EmailAddress = PrimaryContact::EmailAddress
```

In a query, simply request the terminal type:

```taxi
find { Case[] } as {
    primaryEmail: PrimaryEmail    // engine evaluates PrimaryContact then traverses to EmailAddress
}[]
```

##### Using expression types inline in :: chains

Expression types can also be used directly in inline projections without defining a new named type:

```taxi
find { ... } as {
    // Navigate through PrimaryContact to get its email
    contactEmail: PrimaryContact::EmailAddress
    contactName: PrimaryContact::ContactName
}
```

##### Multi-hop chains

Chain multiple expression types together:

```taxi
type PrimaryApplicant inherits Applicant =
    (applicants: Applicant[]) -> applicants.single((IsPrimary) -> IsPrimary == true)

// Navigate: resolve PrimaryApplicant, then get its EmailAddress
type PrimaryApplicantEmail inherits EmailAddress = PrimaryApplicant::EmailAddress
```

```taxi
find { Application[] } as {
    mainEmail: PrimaryApplicantEmail
    // Or inline:
    altEmail: PrimaryApplicant::EmailAddress
}[]
```

##### Why this matters

Without expression types, you'd need to inline the filter logic in every query:

```taxi
// Without expression types — repeated in every query
find { ... } as {
    email: Contact[].single((IsPrimary) -> IsPrimary == true)::EmailAddress
}

// With expression types — readable, defined once
find { ... } as {
    email: PrimaryContact::EmailAddress
}
```

##### Validation



```json
{
  "schema": "model Contact {\n  name: ContactName inherits String\n  email: EmailAddress inherits String\n  isPrimary: IsPrimary inherits Boolean\n}\ntype PrimaryContact inherits Contact =\n  (contacts: Contact[]) -> contacts.single((IsPrimary) -> IsPrimary == true)\ntype PrimaryEmail inherits EmailAddress = PrimaryContact::EmailAddress",
  "query": "given {\n  contacts: Contact[] = [\n    { name: \"Alice\", email: \"alice@example.com\", isPrimary: true },\n    { name: \"Bob\", email: \"bob@example.com\", isPrimary: false }\n  ]\n}\nfind {\n  primaryEmail: PrimaryEmail\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\"primaryEmail\": \"alice@example.com\"}"
}
```



```json
{
  "schema": "model Contact {\n  name: ContactName inherits String\n  email: EmailAddress inherits String\n  isPrimary: IsPrimary inherits Boolean\n}\ntype PrimaryContact inherits Contact =\n  (contacts: Contact[]) -> contacts.single((IsPrimary) -> IsPrimary == true)",
  "query": "given {\n  contacts: Contact[] = [\n    { name: \"Alice\", email: \"alice@example.com\", isPrimary: true },\n    { name: \"Bob\", email: \"bob@example.com\", isPrimary: false }\n  ]\n}\nfind {\n  primaryEmail: PrimaryContact::EmailAddress\n  primaryName: PrimaryContact::ContactName\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\"primaryEmail\": \"alice@example.com\", \"primaryName\": \"Alice\"}"
}
```

---

### 5.6 Define reusable expression types in the schema

**Impact: MEDIUM (eliminates duplication and ensures consistent business logic across queries)**

Expression types define reusable calculations as types in the schema. Once defined, they're used like any other type in queries — the query engine evaluates the expression automatically whenever the type is needed.

##### Preferred form: declare explicit inputs

When defining expression types, declare the input parameters explicitly. This makes the expression self-documenting, defines a clear scope boundary for evaluation, and prevents ambiguity when the same semantic type appears in multiple contexts.

```taxi
// Explicit inputs: each parameter is named with its type
type RemainingSeats inherits Int = (total: TotalSeats, sold: SoldSeats) -> total - sold
type UtilizationRate inherits Decimal = (sold: SoldSeats, total: TotalSeats) -> sold / total
```

Both variable names (`total`, `sold`) and type names (`TotalSeats`, `SoldSeats`) can be used in the expression body — they are equivalent:

```taxi
// These are equivalent:
type RemainingSeats inherits Int = (total: TotalSeats, sold: SoldSeats) -> total - sold
type RemainingSeats inherits Int = (total: TotalSeats, sold: SoldSeats) -> TotalSeats - SoldSeats
```

##### Without explicit inputs (implicit discovery)

Expression types can also omit the input list, letting the engine discover values from context:

```taxi
// Implicit — engine discovers TotalSeats and SoldSeats from the current scope
type RemainingSeats inherits Int = TotalSeats - SoldSeats
```

This is shorter but less explicit about dependencies. Use explicit inputs for shared/schema-defined types.

##### Using expression types in queries

Once defined, use expression types like any other type:

```taxi
find { Flight[] } as {
    flightNumber: FlightNumber
    remaining: RemainingSeats   // engine evaluates the expression automatically
    utilization: UtilizationRate
}[]
```

##### Composing expression types

Expression types can reference other expression types:

```taxi
type DiscountedPrice inherits Decimal = (p: Price, r: DiscountRate) -> p * (1 - r)
type TaxAmount inherits Decimal = (dp: DiscountedPrice, t: TaxRate) -> dp * t
type FinalPrice inherits Decimal = (dp: DiscountedPrice, t: TaxAmount) -> dp + t
```

##### Conditional expression types

```taxi
type CustomerSegment inherits String = when {
    LifetimeValue > 10000 && LastOrderDays < 30 -> "VIP Active"
    LifetimeValue > 10000                        -> "VIP Dormant"
    LastOrderDays < 90                           -> "Regular Active"
    else                                         -> "At Risk"
}
```

##### Key rule: expression types reference types, not field names

**Incorrect (uses raw field names):**

```taxi
// Field names are not valid in expression type definitions
type Bad inherits Int = this.totalSeats - this.soldSeats
```

**Correct (uses semantic types):**

```taxi
type RemainingSeats inherits Int = (total: TotalSeats, sold: SoldSeats) -> total - sold
```

See [expressions-scoping-rules.md](./expressions-scoping-rules.md) for details on how `this.field` access works in different contexts.

##### Validation

**Example 1: Expression type with explicit inputs**



```json
{
  "schema": "model Flight {\n  flightNumber: FlightNumber inherits String\n  totalSeats: TotalSeats inherits Int\n  soldSeats: SoldSeats inherits Int\n}\ntype RemainingSeats inherits Int = (total: TotalSeats, sold: SoldSeats) -> total - sold\ntype UtilizationRate inherits Decimal = (sold: SoldSeats, total: TotalSeats) -> sold / total\nservice FlightService {\n  operation getFlights(): Flight[]\n}",
  "query": "find { Flight[] } as {\n  flightNumber: FlightNumber\n  remaining: RemainingSeats\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getFlights",
      "response": "[{\"flightNumber\": \"QF1\", \"totalSeats\": 200, \"soldSeats\": 150}, {\"flightNumber\": \"BA7\", \"totalSeats\": 300, \"soldSeats\": 300}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"flightNumber\": \"QF1\", \"remaining\": 50}, {\"flightNumber\": \"BA7\", \"remaining\": 0}]"
}
```

**Example 2: Composed expression types with explicit inputs**



```json
{
  "schema": "model Product {\n  name: ProductName inherits String\n  price: Price inherits Decimal\n  taxRate: TaxRate inherits Decimal\n}\ntype TaxAmount inherits Decimal = (p: Price, r: TaxRate) -> p * r\ntype PriceWithTax inherits Decimal = (p: Price, t: TaxAmount) -> p + t\nservice ProductService {\n  operation getProducts(): Product[]\n}",
  "query": "find { Product[] } as {\n  name: ProductName\n  price: Price\n  tax: TaxAmount\n  total: PriceWithTax\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getProducts",
      "response": "[{\"name\": \"Widget\", \"price\": 100.0, \"taxRate\": 0.1}, {\"name\": \"Gadget\", \"price\": 200.0, \"taxRate\": 0.2}]",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "[{\"name\": \"Widget\", \"price\": 100.0, \"tax\": 10.0, \"total\": 110.0}, {\"name\": \"Gadget\", \"price\": 200.0, \"tax\": 40.0, \"total\": 240.0}]"
}
```

---

### 5.7 Use when expressions for conditional logic

**Impact: MEDIUM (enables dynamic categorization and conditional field computation)**

`when` provides conditional logic in projections and expression types. Always include an `else` branch.

##### Inline when in queries

```taxi
find { Order[] } as {
    orderId: OrderId
    tier: String = when {
        OrderTotal > 1000 -> "Premium"
        OrderTotal > 100  -> "Standard"
        else              -> "Basic"
    }
}[]
```

##### Schema-defined when expression types

Define reusable conditional logic as types:

```taxi
type CustomerSegment inherits String = when {
    LifetimeValue > 10000 && LastOrderDays < 30 -> "VIP Active"
    LifetimeValue > 10000                        -> "VIP Dormant"
    LastOrderDays < 90                           -> "Regular Active"
    else                                         -> "At Risk"
}
```

##### Key rules

- **Always include an `else` branch** — missing `else` is an error
- Conditions use comparison operators: `==`, `!=`, `>`, `<`, `>=`, `<=`
- Combine conditions with `&&` and `||`
- Conditions are evaluated top-to-bottom; first match wins
- Expression types can only reference **types**, not field names

**Incorrect (missing else):**

```taxi
// ❌ Missing else branch
tier: String = when {
    OrderTotal > 1000 -> "Premium"
    OrderTotal > 100  -> "Standard"
}
```

**Correct (with else):**

```taxi
// ✅ Always include else
tier: String = when {
    OrderTotal > 1000 -> "Premium"
    OrderTotal > 100  -> "Standard"
    else              -> "Basic"
}
```

##### Examples



```json
{
   "schema": "model Order {\n  id: OrderId inherits String\n  total: OrderTotal inherits Int\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}",
   "query": "find { Order[] } as {\n  id: OrderId\n  tier: String = when {\n    OrderTotal > 1000 -> \"Premium\"\n    OrderTotal > 100  -> \"Standard\"\n    else              -> \"Basic\"\n  }\n}[]",
   "parameters": {},
   "stubs": [{"operationName": "getOrders", "response": "[{\"id\": \"O1\", \"total\": 1500}, {\"id\": \"O2\", \"total\": 50}, {\"id\": \"O3\", \"total\": 500}]"}],
   "expectedJson": "[{\"id\": \"O1\", \"tier\": \"Premium\"}, {\"id\": \"O2\", \"tier\": \"Basic\"}, {\"id\": \"O3\", \"tier\": \"Standard\"}]"
}
```



```json
{
   "schema": "model Product {\n  name: ProductName inherits String\n  price: Price inherits Int\n  inStock: InStock inherits Boolean\n}\ntype Availability inherits String = when {\n  InStock == true && Price < 50 -> \"Available - Budget\"\n  InStock == true -> \"Available\"\n  else -> \"Out of Stock\"\n}\nservice ProductService {\n  operation getProducts(): Product[]\n}",
   "query": "find { Product[] } as {\n  name: ProductName\n  availability: Availability\n}[]",
   "parameters": {},
   "stubs": [{"operationName": "getProducts", "response": "[{\"name\": \"Widget\", \"price\": 10, \"inStock\": true}, {\"name\": \"Gadget\", \"price\": 100, \"inStock\": true}, {\"name\": \"Doohickey\", \"price\": 5, \"inStock\": false}]"}],
   "expectedJson": "[{\"name\": \"Widget\", \"availability\": \"Available - Budget\"}, {\"name\": \"Gadget\", \"availability\": \"Available\"}, {\"name\": \"Doohickey\", \"availability\": \"Out of Stock\"}]"
}
```

---
