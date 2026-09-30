## Patterns

**Impact: MEDIUM**

Common end-to-end patterns that combine multiple features. Includes numeric aggregation (`sum`, `min`, `max` across related collections), dynamic categorisation with `when`, and nested projections with service enrichment. Use these as reference when a query needs to combine features from multiple sections.

---

### 11.1 Common aggregation and summarization patterns

**Impact: MEDIUM (enables business-logic aggregations like totals, extremes, and categorization)**

These patterns combine collection functions, expressions, and `when` blocks to compute summaries and derived fields.

##### Numeric aggregation: sum, min, max

Compute totals and statistics using collection aggregation functions:

```taxi
find { Order[] } as {
    orderId: OrderId
    totalSpent: Decimal = OrderItem[].sum((UnitPrice) -> UnitPrice)
    cheapestItem: Decimal = OrderItem[].min((UnitPrice) -> UnitPrice)
    mostExpensive: Decimal = OrderItem[].max((UnitPrice) -> UnitPrice)
}[]
```

**Note:** The callback in `sum`, `min`, and `max` receives each element of the collection. Use type-based callbacks when the type is unambiguous:

```taxi
// ✅ Preferred: type-based — TaxiQL finds the right field
Transaction[].sum((TransactionAmount) -> TransactionAmount)

// ⚠️ Less preferred: field-based — coupled to field name
Transaction[].sum((t:Transaction) -> t.amount)
```

##### Dynamic categorization with `when`

Classify data into categories based on runtime values:

```taxi
find { Customer[] } as {
    name: CustomerName
    segment: String = when {
        LifetimeValue > 10000 && DaysSinceLastOrder < 30 -> "VIP Active"
        LifetimeValue > 10000                            -> "VIP Dormant"
        DaysSinceLastOrder < 90                          -> "Regular Active"
        else                                             -> "At Risk"
    }
}[]
```

Always include an `else` branch to handle unmatched cases.

##### Inline derived fields

Combine source values to compute new fields:

```taxi
find { OrderItem[] } as {
    lineTotal: Decimal = UnitPrice * Quantity
    discounted: Decimal = (UnitPrice * Quantity) * (1 - DiscountRate)
    displayPrice: Decimal = UnitPrice.round(2)
}[]
```

##### Validation



```json
{
  "schema": "model Sale {\n  product: ProductName inherits String\n  amount: SaleAmount inherits Decimal\n}",
  "query": "given {\n    Sale[] = [\n        { product: \"Widget\", amount: 150.0 },\n        { product: \"Gadget\", amount: 300.0 },\n        { product: \"Widget\", amount: 200.0 }\n    ]\n}\nfind {\n    totalRevenue: Decimal = Sale[].sum((SaleAmount) -> SaleAmount)\n    bestSale: Decimal = Sale[].max((SaleAmount) -> SaleAmount)\n    worstSale: Decimal = Sale[].min((SaleAmount) -> SaleAmount)\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n  \"totalRevenue\": 650.0,\n  \"bestSale\": 300.0,\n  \"worstSale\": 150.0\n}"
}
```



```json
{
  "schema": "model Customer {\n  name: CustomerName inherits String\n  lifetimeValue: LifetimeValue inherits Decimal\n  daysSinceLastOrder: DaysSinceLastOrder inherits Int\n}",
  "query": "given {\n    Customer[] = [\n        { name: \"Alice\", lifetimeValue: 15000.0, daysSinceLastOrder: 10 },\n        { name: \"Bob\", lifetimeValue: 15000.0, daysSinceLastOrder: 60 },\n        { name: \"Charlie\", lifetimeValue: 500.0, daysSinceLastOrder: 45 },\n        { name: \"Diana\", lifetimeValue: 200.0, daysSinceLastOrder: 180 }\n    ]\n}\nfind { Customer[] } as {\n    name: CustomerName\n    segment: String = when {\n        LifetimeValue > 10000 && DaysSinceLastOrder < 30 -> \"VIP Active\"\n        LifetimeValue > 10000 -> \"VIP Dormant\"\n        DaysSinceLastOrder < 90 -> \"Regular Active\"\n        else -> \"At Risk\"\n    }\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n  { \"name\": \"Alice\", \"segment\": \"VIP Active\" },\n  { \"name\": \"Bob\", \"segment\": \"VIP Dormant\" },\n  { \"name\": \"Charlie\", \"segment\": \"Regular Active\" },\n  { \"name\": \"Diana\", \"segment\": \"At Risk\" }\n]"
}
```

---

### 11.2 Nested projection with enrichment from services

**Impact: HIGH (enables hierarchical data composition where nested items are enriched from separate services)**

When projecting nested collections, each nested item can also trigger discovery — TaxiQL automatically calls services to populate missing fields at every level of nesting.

##### How nested enrichment works

```taxi
find { Invoice[] } as {
    invoiceNumber: InvoiceNumber
    items: InvoiceItem[] as {
        // These fields are not on InvoiceItem — TaxiQL discovers them
        // via ProductId → ProductService.getProduct
        productName: ProductName     // Discovered from ProductService
        category: ProductCategory    // Discovered from ProductService
        quantity: Quantity           // From InvoiceItem directly
        lineTotal: Decimal = UnitPrice * Quantity  // Computed inline
    }[]
}[]
```

**What happens:**
1. `find { Invoice[] }` — fetches all invoices from `InvoiceService`
2. `items: InvoiceItem[] as {...}[]` — iterates over each item in `invoice.items`
3. For each `InvoiceItem`, TaxiQL finds `ProductName` and `ProductCategory` using the `ProductId` key
4. Each nested item triggers a separate service call if needed

##### Key principle

Each nested projection scope has its own discovery context. The data visible to the nested `as {}` block is:
- The current nested object (e.g., `InvoiceItem`)
- Any data already in scope from the outer projection (e.g., `Invoice`)
- Results from any service calls triggered by the available keys

##### Nested scope with outer data access

Use named scopes to access outer-level data from within a nested projection:

```taxi
find { Order[] } as (order: Order) -> {
    orderId: OrderId
    items: OrderItem[] as (item: OrderItem) -> {
        productName: ProductName
        quantity: Quantity
        // 'order' from the outer scope is available here
        orderDate: OrderDate = order::OrderDate
    }[]
}[]
```

##### Validation



```json
{
  "schema": "model Order {\n  orderId: OrderId inherits String\n  items: OrderItem[]\n}\nmodel OrderItem {\n  productId: ProductId inherits String\n  quantity: Quantity inherits Int\n  unitPrice: UnitPrice inherits Decimal\n}\nclosed model Product {\n  @Id id: ProductId\n  name: ProductName inherits String\n  category: ProductCategory inherits String\n}\nservice OrderService {\n  operation getOrders(): Order[]\n}\nservice ProductService {\n  operation getProduct(ProductId): Product\n}",
  "query": "find { Order[] } as {\n    orderId: OrderId\n    items: OrderItem[] as {\n        productName: ProductName\n        category: ProductCategory\n        quantity: Quantity\n        lineTotal: Decimal = UnitPrice * Quantity\n    }[]\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getOrders",
      "response": "[{\"orderId\": \"ORD-001\", \"items\": [{\"productId\": \"prod-1\", \"quantity\": 2, \"unitPrice\": 25.00}]}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getProduct",
      "response": "{\"id\": \"prod-1\", \"name\": \"Premium Widget\", \"category\": \"Hardware\"}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "{\"orderId\": \"ORD-001\", \"items\": [{\"productName\": \"Premium Widget\", \"category\": \"Hardware\", \"quantity\": 2, \"lineTotal\": 50.0}]}"
}
```



```json
{
  "schema": "model Invoice {\n  invoiceNumber: InvoiceNumber inherits String\n  items: InvoiceItem[]\n}\nmodel InvoiceItem {\n  productId: ProductId inherits String\n  quantity: Quantity inherits Int\n  unitPrice: UnitPrice inherits Decimal\n}\nmodel Product {\n  @Id id: ProductId\n  name: ProductName inherits String\n  category: ProductCategory inherits String\n}\nservice InvoiceService {\n  operation getInvoices(): Invoice[]\n}\nservice ProductService {\n  operation getProduct(ProductId): Product\n}",
  "query": "find { Invoice[] } as {\n    invoiceNumber: InvoiceNumber\n    items: InvoiceItem[] as {\n        productName: ProductName\n        quantity: Quantity\n        lineTotal: Decimal = UnitPrice * Quantity\n    }[]\n    invoiceTotal: Decimal = InvoiceItem[].sum((UnitPrice) -> UnitPrice)\n}[]",
  "parameters": {},
  "stubs": [
    {
      "operationName": "getInvoices",
      "response": "[{\"invoiceNumber\": \"INV-001\", \"items\": [{\"productId\": \"p1\", \"quantity\": 3, \"unitPrice\": 10.0}, {\"productId\": \"p2\", \"quantity\": 1, \"unitPrice\": 50.0}]}]",
      "echoInput": false,
      "conditionalResponses": []
    },
    {
      "operationName": "getProduct",
      "response": "{\"id\": \"p1\", \"name\": \"Widget\", \"category\": \"Hardware\"}",
      "echoInput": false,
      "conditionalResponses": []
    }
  ],
  "expectedJson": "{\"invoiceNumber\": \"INV-001\", \"items\": [{\"productName\": \"Widget\", \"quantity\": 3, \"lineTotal\": 30.0}, {\"productName\": \"Widget\", \"quantity\": 1, \"lineTotal\": 50.0}], \"invoiceTotal\": 60.0}"
}
```

---
