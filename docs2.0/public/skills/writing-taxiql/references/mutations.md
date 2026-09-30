## Mutations

**Impact: HIGH**

Write operations never happen implicitly. The `call` directive must be used explicitly to invoke a `write operation`. Covers single vs batch writes and how the engine constructs inputs from the current query context.

---

### 7.1 Write operations require explicit call

**Impact: HIGH (mutations never happen implicitly — prevents accidental data modification)**

Read operations are called implicitly during queries. Write operations (marked with the `write` keyword) must be called explicitly using the `call` directive.

##### Declaring write operations

```taxi
service PersonService {
    // Read operation — called implicitly during queries
    operation findPerson(PersonId): Person

    // Write operation — must be called explicitly
    write operation updatePerson(Person): Person
}
```

##### Invoking mutations

Use `call Service::operationName`:

```taxi
// With given data (as object)
given {
    customer: Customer = { id: 'CUST-001', fullName: 'Alice' }
}
call CustomerDb::saveCustomer

// After finding data
find { Person }
call PersonService::updatePerson

// With a projection before the mutation
find { Film[] } as {
    id: FilmId
    title: Title = upperCase(Title)
    rating: ReviewScore
}
call FilmDatabase::saveFilm
```

##### Single vs batch

The input type determines processing mode:

```taxi
service FilmService {
    // Processes one at a time
    write operation saveSingle(Film): Film

    // Processes in batches
    write operation saveBatch(Film[]): Film[]
}
```

##### Input construction

TaxiQL automatically constructs operation inputs from available data in the query context. The engine matches types from the current scope to the operation's parameter types.

##### Examples



```json
{
   "schema": "model Customer {\n  id: CustomerId inherits String\n  fullName: CustomerName inherits String\n}\nservice CustomerDb {\n  write operation saveCustomer(Customer): Customer\n}",
   "query": "given {\n  customer: Customer = { id: 'CUST-001', fullName: 'Alice' }\n}\ncall CustomerDb::saveCustomer",
   "parameters": {},
   "stubs": [{"operationName": "saveCustomer", "response": "", "echoInput": true}],
   "expectedJson": "{\"id\": \"CUST-001\", \"fullName\": \"Alice\"}"
}
```

---
