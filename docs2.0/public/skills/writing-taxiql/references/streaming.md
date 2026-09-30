## Streaming

**Impact: MEDIUM**

Using `stream {}` instead of `find {}` for continuous event subscriptions. Covers basic streams, `filterEach`, projections on streams (requires `[]` suffix), and combining streams with union (`|`) and intersection (`&`).

---

### 8.1 Use stream for subscribing to event streams

**Impact: MEDIUM (enables real-time data processing with familiar TaxiQL syntax)**

The `stream` keyword subscribes to a continuous stream of events instead of fetching static data.

##### Basic streams

```taxi
stream { OrderEvent }
```

##### Stream projections

Transform each event as it arrives. The trailing `[]` is REQUIRED when projecting a stream:

```taxi
stream { StockPrice } as {
    symbol: StockSymbol
    updateReceived: Instant = now()
    currentPrice: StockPrice
}[]
```

Omitting the `[]` creates an aggregating projection, which is not allowed on streams and fails at runtime.

##### Filtering streams

Use `filterEach` to select specific events:

```taxi
stream { StockQuotes.filterEach(StockSymbol -> StockSymbol == 'AAPL') }
```

##### Union streams (either/or)

Emit when either event occurs:

```taxi
stream { TradeEvent | QuoteEvent }
```

##### Intersection streams (both required)

Emit only when both events have occurred:

```taxi
stream { CustomerUpdate & AddressUpdate }
```

##### Key differences from find

- `stream` produces a continuous flow of results, not a single response
- Use `filterEach` instead of `.filter()` for stream filtering
- Projections transform each event individually and REQUIRE the trailing `[]` (`as { ... }[]`)
- Streams can use union (`|`) and intersection (`&`) for combining event sources

---
