## Advanced Features

**Impact: LOW**

Less frequently needed capabilities. User-defined (composed) functions in the schema for reusable transformation logic, and throwing errors using TaxiQL's casting syntax (`throw((ErrorType) { ... })`).

---

### 12.1 Throw errors using casting syntax

**Impact: LOW (enables validation and error handling in queries and functions)**

TaxiQL uses a casting syntax for errors since Taxi has no constructors. Errors are fatal — there is no catch mechanism.

##### Defining error models

```taxi
import com.orbitalhq.errors.Error

@ResponseCode(403)
model ForbiddenError inherits Error {
    message: ErrorMessage
}
```

##### Throwing errors

```taxi
// Throw an error using casting syntax
throw((ForbiddenError) { message: "Access denied" })
```

##### In validation functions

```taxi
function validateAge(age: Age): Age ->
    when {
        age < 18 -> throw("Age must be 18 or over")
        else -> age
    }
```

##### Custom response bodies

```taxi
import taxi.http.ResponseBody

model BadRequestError inherits Error {
    @ResponseBody
    error: {
        errorCode: String
        message: String
    }
}

throw((BadRequestError) {
    error: { errorCode: 'E1234', message: "Invalid input" }
})
```

##### Validation

Note: When a throw is actually executed, the query terminates with an error (HTTP 500). These examples validate the throw syntax is correct by demonstrating the non-throwing branch executes successfully.



```json
{
  "schema": "import com.orbitalhq.errors.Error\n\n@ResponseCode(403)\nmodel ForbiddenError inherits Error {\n  message: ErrorMessage inherits String\n}",
  "query": "given { age: Int = 20 }\nfind {\n  result: String = when {\n    age < 18 -> throw((ForbiddenError) { message: \"Too young\" })\n    else -> \"Access granted\"\n  }\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n  \"result\": \"Access granted\"\n}"
}
```



```json
{
  "schema": "import com.orbitalhq.errors.Error\n\n@ResponseCode(400)\nmodel BadRequestError inherits Error {\n  errorCode: ErrorCode inherits String\n  message: ErrorMessage inherits String\n}",
  "query": "given { input: String = \"valid\" }\nfind {\n  processed: String = when {\n    input == \"invalid\" -> throw((BadRequestError) { errorCode: \"E001\", message: \"Invalid input\" })\n    else -> concat(\"Processed: \", input)\n  }\n}",
  "parameters": {},
  "stubs": [],
  "expectedJson": "{\n  \"processed\": \"Processed: valid\"\n}"
}
```

---

### 12.2 User-defined and composed functions in TaxiQL

**Impact: LOW (enables reusable transformation logic defined in the schema)**

TaxiQL supports defining functions in the schema with a body — these are called "composed functions". They wrap common transformation logic and can be called in queries.

##### Defining composed functions

```taxi
// Define in schema
function formatDisplayName(first: FirstName, last: LastName): String ->
    concat(last, ', ', first).upperCase()

// Parameters must use named types (not raw String/Int)
function applyDiscount(price: Price, rate: DiscountRate): Decimal ->
    price * (1 - rate)
```

##### Calling functions in queries

```taxi
find { Person[] } as {
    display: String = formatDisplayName(FirstName, LastName)
    initials: String = concat(FirstName.left(1), '.', LastName.left(1), '.')
}[]
```

Parameters are resolved by type from the current scope — the engine finds `FirstName` and `LastName` from the current `Person` object.

##### Using stdlib functions

Standard library functions are called as regular function calls:

```taxi
find { Customer[] } as {
    upperName: String = upperCase(CustomerName)
    trimmedEmail: String = lowerCase(trim(EmailAddress))
    fullName: String = concat(FirstName, ' ', LastName)
}[]
```

**Note:** String functions use regular call syntax (`upperCase(x)`), not dot syntax (`x.upperCase()`). The dot syntax form is not supported. See `problems/string-extension-syntax.md`.

##### Validation



```json
{
  "schema": "type FirstName inherits String\ntype LastName inherits String\n\nmodel Person {\n  firstName: FirstName\n  lastName: LastName\n}\n\nfunction formatDisplayName(first: FirstName, last: LastName): String ->\n    concat(last, \", \", first).upperCase()",
  "query": "given {\n    Person[] = [\n        { firstName: \"John\", lastName: \"Doe\" },\n        { firstName: \"Jane\", lastName: \"Smith\" }\n    ]\n}\nfind { Person[] } as {\n    display: String = formatDisplayName(FirstName, LastName)\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n  { \"display\": \"DOE, JOHN\" },\n  { \"display\": \"SMITH, JANE\" }\n]"
}
```



```json
{
  "schema": "type CustomerName inherits String\ntype EmailAddress inherits String\n\nmodel Customer {\n  name: CustomerName\n  email: EmailAddress\n}",
  "query": "given {\n    Customer[] = [\n        { name: \"Alice Smith\", email: \"  alice@example.com  \" },\n        { name: \"bob jones\", email: \"BOB@EXAMPLE.COM\" }\n    ]\n}\nfind { Customer[] } as {\n    upperName: String = upperCase(CustomerName)\n    trimmedEmail: String = lowerCase(trim(EmailAddress))\n}[]",
  "parameters": {},
  "stubs": [],
  "expectedJson": "[\n  { \"upperName\": \"ALICE SMITH\", \"trimmedEmail\": \"alice@example.com\" },\n  { \"upperName\": \"BOB JONES\", \"trimmedEmail\": \"bob@example.com\" }\n]"
}
```

---
