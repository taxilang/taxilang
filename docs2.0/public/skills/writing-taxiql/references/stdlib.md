## Standard Library

**Impact: MEDIUM**

Built-in functions available in all queries: string manipulation (`upperCase`, `concat`, `trim`), math aggregation (`sum`, `min`, `max`, `round`), collection operations (`filter`, `single`, `getAtIndex`, `map`), date/time helpers (`now`, `parseDate`), type transformation (`convert`, `toRawType`), and boolean aggregation (`allOf`, `anyOf`, `noneOf`).

---

### 6.1 Use allOf, anyOf, noneOf for boolean aggregation

**Impact: MEDIUM (simplifies complex boolean logic into reusable, readable expressions)**

Taxi provides three boolean aggregation functions for combining multiple boolean values into a single result. They are best used as expression types in the schema for reusable business rules.

##### Functions

| Function | Description | Equivalent |
|----------|-------------|------------|
| `allOf(Boolean...)` | True if ALL are true | Logical AND |
| `anyOf(Boolean...)` | True if ANY are true | Logical OR |
| `noneOf(Boolean...)` | True if NONE are true | Logical NOR |

##### As schema-defined expression types (preferred)

```taxi
type HasPremiumAccess inherits Boolean by allOf(IsActive, HasSufficientFunds, IsVerified)
type IsVerified inherits Boolean by anyOf(HasEmailVerification, HasPhoneVerification)
type HasNoElevatedRoles inherits Boolean by noneOf(IsAdmin, IsEditor)
```

##### Inline in queries

```taxi
find { Customer[] } as {
    eligible: Boolean = allOf(IsVerified, HasSufficientIncome, HasNoCCJs)
}[]
```

##### Examples



```json
{
   "schema": "model Customer {\n  customerName: CustomerName inherits String\n  isActive: IsActive inherits Boolean\n  hasSufficientFunds: HasSufficientFunds inherits Boolean\n  isVerified: IsVerified inherits Boolean\n}\ntype HasPremiumAccess inherits Boolean by allOf(IsActive, HasSufficientFunds, IsVerified)\nservice CustomerService {\n  operation getCustomers(): Customer[]\n}",
   "query": "find { Customer[] } as {\n  customerName: CustomerName\n  hasPremiumAccess: HasPremiumAccess\n}[]",
   "parameters": {},
   "stubs": [{"operationName": "getCustomers", "response": "[{\"customerName\": \"Alice\", \"isActive\": true, \"hasSufficientFunds\": true, \"isVerified\": true}, {\"customerName\": \"Bob\", \"isActive\": true, \"hasSufficientFunds\": false, \"isVerified\": true}]"}],
   "expectedJson": "[{\"customerName\": \"Alice\", \"hasPremiumAccess\": true}, {\"customerName\": \"Bob\", \"hasPremiumAccess\": false}]"
}
```

---

### 6.2 Collection functions in TaxiQL's standard library

**Impact: HIGH (essential for filtering, transforming, and extracting data from arrays)**

TaxiQL provides a rich set of collection functions for working with arrays.

##### Core collection functions

| Function | Signature | Description |
|----------|-----------|-------------|
| `filter` | `T[].filter((T) -> Boolean): T[]` | Keep items matching predicate |
| `map` | `T[].map((T) -> A): A[]` | Transform each item |
| `first` | `T[].first(): T` | First item (error if empty) |
| `last` | `T[].last(): T` | Last item (error if empty) |
| `getAtIndex` | `T[].getAtIndex(Int): T` | Item at index (error if out of bounds) |
| `single` | `T[].single((T) -> Boolean): T` | One item matching predicate (error if 0 or 2+) |
| `singleBy` | `T[].singleBy((T) -> A, A): T` | Like single, cached for repeated lookups |
| `exactlyOne` | `T[].exactlyOne(): T` | Sole item in collection (error if not exactly 1) |
| `contains` | `T[].contains(T): Boolean` | Check if collection contains item |
| `intersection` | `intersection(T[], T[]): T[]` | Common elements between two collections |

##### Boolean collection functions

| Function | Signature | Description |
|----------|-----------|-------------|
| `all` | `T[].all((T) -> Boolean): Boolean` | True if all match |
| `any` | `T[].any((T) -> Boolean): Boolean` | True if any match |
| `none` | `T[].none((T) -> Boolean): Boolean` | True if none match |

##### Aggregation functions

| Function | Signature | Description |
|----------|-----------|-------------|
| `sum` | `T[].sum((T) -> A): A` | Sum values from callback |
| `min` | `T[].min((T) -> A): A` | Minimum value from callback |
| `max` | `T[].max((T) -> A): A` | Maximum value from callback |
| `fold` | `T[].fold(A, (T, A) -> A): A` | Reduce to accumulated value |
| `reduce` | `T[].reduce((T, A) -> A): A` | Like fold without explicit initial |

##### Other collection functions

| Function | Signature | Description |
|----------|-----------|-------------|
| `joinToString` | `T[].joinToString(String, String?, String?): String` | Join to string |
| `listOf` | `listOf(T...): T[]` | Create array from values |

##### Usage patterns

**Filtering:**
```taxi
find { Order[] } as {
    pendingOrders: Order[].filter((OrderStatus) -> OrderStatus == 'PENDING')
    highValue: Order[].filter((OrderTotal) -> OrderTotal > 1000)
}[]
```

**Extracting single items:**
```taxi
find { Customer[] } as {
    primaryAddress: Address[].single((IsPrimary) -> IsPrimary == true)
}[]
```

**Mapping:**
```taxi
find { Invoice[] } as {
    supplierNames: Supplier[].map((Supplier) -> Supplier::SupplierName)
}[]
```

**Checking membership:**
```taxi
given {
    order: Order = { id: 'order-1', status: 'PENDING' }
}
find {
    isValidStatus: listOf('PENDING', 'PROCESSING', 'SHIPPED').contains(order.status)
}
```

##### Lambda parameter best practice

Use type-based access in lambda parameters:

```taxi
// ✅ Preferred: type-based
Order[].filter((OrderStatus) -> OrderStatus == 'PENDING')

// ⚠️ Less preferred: field-based
Order[].filter((o) -> o.status == 'PENDING')
```

##### Validation



```json
{
  "schema": "model Order {\n  id: OrderId inherits String\n  status: OrderStatus inherits String\n  total: OrderTotal inherits Decimal\n}",
  "query": "given {\n    Order[] = [\n        { id: \"o1\", status: \"PENDING\", total: 150.00 },\n        { id: \"o2\", status: \"SHIPPED\", total: 500.00 },\n        { id: \"o3\", status: \"PENDING\", total: 1500.00 }\n    ]\n}\nfind {\n    Order[].filter((OrderStatus) -> OrderStatus == \"PENDING\")\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n   {\n      \"id\": \"o1\",\n      \"status\": \"PENDING\",\n      \"total\": 150.00\n   },\n   {\n      \"id\": \"o3\",\n      \"status\": \"PENDING\",\n      \"total\": 1500.00\n   }\n]"
}
```



```json
{
  "schema": "model Order {\n  id: OrderId inherits String\n  total: OrderTotal inherits Decimal\n}",
  "query": "given {\n    Order[] = [\n        { id: \"o1\", total: 100.00 },\n        { id: \"o2\", total: 200.00 },\n        { id: \"o3\", total: 300.00 }\n    ]\n}\nfind {\n    totalRevenue: Decimal = Order[].sum((OrderTotal) -> OrderTotal)\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n   \"totalRevenue\": 600.0\n}"
}
```

---

### 6.3 Date and time functions in TaxiQL's standard library

**Impact: MEDIUM (enables date arithmetic and current-time references in queries)**

Taxi provides functions for working with dates and times. These are evaluated locally.

##### Available date functions

| Function | Signature | Description |
|----------|-----------|-------------|
| `now` | `now(): Instant` | Current point in time (with timezone) |
| `currentDate` | `currentDate(): Date` | Current date |
| `currentDateTime` | `currentDateTime(): DateTime` | Current date and time |
| `currentTime` | `currentTime(): Time` | Current time |
| `addDays` | `addDays(T, Int): T` | Add days to date/time |
| `addMinutes` | `addMinutes(T, Int): T` | Add minutes |
| `addSeconds` | `addSeconds(T, Int): T` | Add seconds |
| `parseDate` | `parseDate(String): T` | Parse string to date type |

##### Importing date functions

Date functions require imports:

```taxi
import taxi.stdlib.dates.currentDate
import taxi.stdlib.dates.now
```

##### Usage in projections

```taxi
find { Order[] } as {
    orderId: OrderId
    processedAt: Instant = now()
    dueDate: Date = addDays(currentDate(), 30)
}[]
```

##### Date formatting with @Format

Control how dates are displayed using `@Format`:

```taxi
// Inline format annotation
find { Event } as {
    @Format("yyyy-MM-dd'T'HH:mm:ssXXX")
    isoTimestamp: Instant

    @Format("dd/MM/yyyy hh:mm a z")
    readableTimestamp: Instant
}

// Format defined on a named type
@Format("yyyy-MM-dd'T'HH:mm:ssXXX")
type FormattedInstant inherits Instant

find { Event } as {
    withFormattedType: (FormattedInstant) Instant
}
```

##### Date comparisons in filters and when expressions

```taxi
find { Order[] } as {
    status: String = when {
        OrderDate < currentDate() -> "Past"
        OrderDate == currentDate() -> "Today"
        else -> "Future"
    }
}[]
```

##### Validation



```json
{
  "schema": "",
  "query": "given { timestamp: Instant = parseDate(\"2023-12-25T14:30:00Z\")}\nfind {\n    @Format(\"yyyy-MM-dd'T'HH:mm:ssXXX\")\n    isoTimestamp : Instant\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n   \"isoTimestamp\": \"2023-12-25T14:30:00Z\"\n}"
}
```



```json
{
  "schema": "",
  "query": "given { orderDate: Date = parseDate(\"2024-01-15\")}\nfind {\n    orderDate: Date\n    dueDate: Date = addDays(orderDate, 30)\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n   \"orderDate\": \"2024-01-15\",\n   \"dueDate\": \"2024-02-14\"\n}"
}
```

---

### 6.4 Math aggregation and rounding functions in TaxiQL's standard library

**Impact: MEDIUM (essential for computing totals, extremes, and formatted numeric values)**

TaxiQL's standard library provides aggregation functions for collections and a rounding function for Decimal values.

##### Aggregation functions

These functions operate on collections and take a callback to extract the numeric value:

| Function | Signature | Description |
|----------|-----------|-------------|
| `sum` | `T[].sum((T) -> A): A` | Sum all values from callback |
| `min` | `T[].min((T) -> A): A` | Minimum value from callback |
| `max` | `T[].max((T) -> A): A` | Maximum value from callback |

##### Rounding function

| Function | Signature | Description |
|----------|-----------|-------------|
| `round` | `Decimal.round(precision: Int): Decimal` | Round to N decimal places |

##### Aggregation usage

```taxi
find { Order[] } as {
    orderId: OrderId
    totalSpent: Decimal = OrderItem[].sum((item) -> item::Price * item::Quantity)
    cheapestItem: Decimal = OrderItem[].min((item) -> item::Price)
    mostExpensive: Decimal = OrderItem[].max((item) -> item::Price)
}[]
```

When the callback extracts a single typed value (not a computed expression), prefer the type-based form:

```taxi
// ✅ Preferred: type-based callback
OrderItem[].sum((Price) -> Price)
OrderItem[].max((Price) -> Price)

// ⚠️ Less preferred: field-based (couples to field name)
OrderItem[].sum((item) -> item.price)
```

##### Rounding usage

`round()` is an extension function called on a `Decimal` value:

```taxi
find { Product[] } as {
    name: ProductName
    price: Price
    displayPrice: Decimal = Price.round(2)   // 2 decimal places
}[]
```

##### Validation



```json
{
  "schema": "model OrderItem {\n  name: ItemName inherits String\n  price: Price inherits Decimal\n  quantity: Quantity inherits Int\n}",
  "query": "given {\n    OrderItem[] = [\n        { name: \"Apple\", price: 1.50, quantity: 3 },\n        { name: \"Banana\", price: 0.75, quantity: 5 },\n        { name: \"Cherry\", price: 3.00, quantity: 2 }\n    ]\n}\nfind {\n    totalSpent: Decimal = OrderItem[].sum((Price) -> Price)\n    highestPrice: Decimal = OrderItem[].max((Price) -> Price)\n    lowestPrice: Decimal = OrderItem[].min((Price) -> Price)\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n  \"totalSpent\": 5.25,\n  \"highestPrice\": 3.00,\n  \"lowestPrice\": 0.75\n}"
}
```



```json
{
  "schema": "model Product {\n  name: ProductName inherits String\n  price: Price inherits Decimal\n}",
  "query": "given {\n    Product[] = [\n        { name: \"Widget\", price: 9.99 },\n        { name: \"Gadget\", price: 24.99 },\n        { name: \"Doohickey\", price: 4.99 }\n    ]\n}\nfind { Product[] } as {\n    name: ProductName\n    price: Price\n    roundedPrice: Decimal = Price.round(1)\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n  { \"name\": \"Widget\", \"price\": 9.99, \"roundedPrice\": 10.0 },\n  { \"name\": \"Gadget\", \"price\": 24.99, \"roundedPrice\": 25.0 },\n  { \"name\": \"Doohickey\", \"price\": 4.99, \"roundedPrice\": 5.0 }\n]"
}
```

---

### 6.5 String functions in TaxiQL's standard library

**Impact: MEDIUM (enables text manipulation and formatting in projections)**

Taxi's standard library provides functions for string manipulation. These are evaluated locally — they don't push computation to source systems. Use regular function call syntax.

##### Available string functions

| Function | Signature | Description |
|----------|-----------|-------------|
| `upperCase` | `upperCase(String): String` | Convert to uppercase |
| `lowerCase` | `lowerCase(String): String` | Convert to lowercase |
| `trim` | `trim(String): String` | Remove leading/trailing whitespace |
| `left` | `left(String, Int): String` | Leftmost N characters |
| `right` | `right(String, Int): String` | Rightmost N characters |
| `mid` | `mid(String, Int, Int): String` | Substring (inclusive start, exclusive end) |
| `length` | `length(String): Int` | String length |
| `replace` | `replace(String, String, String): String` | Replace occurrences |
| `containsString` | `containsString(String, String): Boolean` | Check if contains substring |
| `indexOf` | `indexOf(String, String): Int` | Index of substring |
| `concat` | `concat(Any...): String` | Concatenate values |

##### Usage in projections

```taxi
find { Person[] } as {
    upperName: String = upperCase(FirstName)
    fullName: String = concat(FirstName, ' ', LastName)
    initials: String = concat(FirstName.left(1), LastName.left(1))
    trimmedEmail: String = trim(EmailAddress)
}[]
```

##### Extension function syntax

Some functions can also be called with dot syntax on the value:

```taxi
find { Person[] } as {
    initials: String = concat(FirstName.left(1), LastName.left(1))
}[]
```

##### Examples



```json
{
   "schema": "model Person {\n  firstName: FirstName inherits String\n  lastName: LastName inherits String\n}\nservice PersonService {\n  operation getPeople(): Person[]\n}",
   "query": "find { Person[] } as {\n  upperName: String = upperCase(FirstName)\n  fullName: String = concat(FirstName, ' ', LastName)\n}[]",
   "parameters": {},
   "stubs": [{"operationName": "getPeople", "response": "[{\"firstName\": \"Alice\", \"lastName\": \"Smith\"}, {\"firstName\": \"Bob\", \"lastName\": \"Jones\"}]"}],
   "expectedJson": "[{\"upperName\": \"ALICE\", \"fullName\": \"Alice Smith\"}, {\"upperName\": \"BOB\", \"fullName\": \"Bob Jones\"}]"
}
```

---

### 6.6 Type transformation functions in TaxiQL's standard library

**Impact: LOW (enables explicit type conversion and semantic type stripping)**

TaxiQL provides two transformation functions for working with types at runtime.

##### convert

Converts a source value into a target type using only locally available data. No service calls are made.

```taxi
// Convert a source object to a compatible target type
given { src: SourceModel = { ... } }
find {
    tgt: TargetModel = convert(src, TargetModel)
}
```

**Important:** `convert` is less powerful than a standard projection (`A as B`):
- Only the data provided in `source` is considered
- No graph searches or remote invocations are performed
- Types must share compatible field types for conversion to succeed

Use a projection (`as`) when you need service discovery; use `convert` when you want a fast, local-only type coercion.

##### toRawType

Removes semantic typing from a scalar value, returning the underlying primitive. Useful for comparing values that have different semantic types but the same base type.

```taxi
type PriceUSD inherits Decimal
type PriceGBP inherits Decimal

// PriceUSD and PriceGBP cannot be directly compared
// toRawType strips the semantic type so comparison works
given { usd: PriceUSD = 100.0 }
find {
    rawPrice: Decimal = toRawType(usd)   // Returns 100.0 as plain Decimal
}
```

**Notes:**
- Works on scalar values and arrays of scalars
- Does **not** work on objects (Taxi's type system needs to know the structure)
- When called on an array, removes semantic types from all members

##### Validation



```json
{
  "schema": "type PriceUSD inherits Decimal\ntype PriceGBP inherits Decimal",
  "query": "given { usdPrice: PriceUSD = 100.0 }\nfind {\n    rawValue: Decimal = toRawType(usdPrice)\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n  \"rawValue\": 100.0\n}"
}
```



```json
{
  "schema": "model Source {\n  name: SourceName inherits String\n  value: SourceValue inherits Decimal\n}\nmodel Target {\n  name: SourceName\n  value: SourceValue\n}",
  "query": "given { src: Source = { name: \"test\", value: 42.0 } }\nfind {\n    tgt: Target = convert(src, Target)\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n  \"tgt\": { \"name\": \"test\", \"value\": 42.0 }\n}"
}
```

---
