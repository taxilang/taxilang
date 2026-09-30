# Describing HTTP services in Taxi

> If the service already has an OpenAPI, Avro or Protobuf spec, prefer adding Taxi metadata to that spec
> (see https://taxilang.org/docs/other-api-specs/working-with-other-api-specs) rather than hand-writing the service.
> Hand-written Taxi is the right choice when there is no spec, or when conciseness matters.

## Authentication

Auth tokens are not declared in Taxi. They are configured by the runtime that calls the service
(e.g. Orbital's `auth.conf`), keyed by the fully-qualified service name. Never put credentials in a `.taxi` file.

## Imports

```taxi
import taxi.http.HttpOperation
import taxi.http.PathVariable
import taxi.http.QueryVariable
import taxi.http.HttpHeader
import taxi.http.HttpService
```

## Service with a base URL

```taxi
@HttpService(baseUrl = "https://people.example.com")
service PeopleService {
   @HttpOperation(method = "GET", url = "/people")
   operation listAllPeople():Person[]

   @HttpOperation(method = "GET", url = "/people/{id}")
   operation getPerson(@PathVariable("id") id : PersonId):Person
}
```

## Service with absolute URLs (no base URL)

```taxi
service PeopleService {
   @HttpOperation(method = "GET", url = "https://people.example.com/people")
   operation listAllPeople():Person[]
}
```

## Path variables

```taxi
@HttpOperation(method = "GET", url = "https://pets.com/pets/{petId}")
operation getPetById(@PathVariable("petId") id : PetId):Pet
```

- The name in `@PathVariable("...")` must match the `{...}` placeholder in the
  URL.
- The parameter **type** must be a **semantic type** (not bare `String`/`Int`).
  Bare primitives are silently ignored.

## Query parameters

```taxi
@HttpOperation(method = "GET", url = "https://people.com/people")
operation listPeople(@QueryVariable("apiKey") key : ApiKey):Person[]
```

Optional query params — make the type nullable:
```taxi
operation searchPeople(@QueryVariable("q") query : SearchQuery?):Person[]
```

## Headers

Fixed header on the operation:
```taxi
@HttpOperation(method = "GET", url = "/people")
@HttpHeader(name = "Accept", value = "application/json")
operation listPeople():Person[]
```

Header from a parameter:
```taxi
operation listPeople(
   @HttpHeader(name = "Cache-Control", prefix = "max-age=") maxAge : CacheMaxAge
):Person[]
```

## Retries (Orbital)

Retry policies are provided by Orbital, so they are imported from `com.orbitalhq.http.operations`.

```taxi
import com.orbitalhq.http.operations.HttpRetry
import com.orbitalhq.http.operations.HttpFixedRetryPolicy
import com.orbitalhq.http.operations.HttpExponentialRetryPolicy

// Fixed delay between retries
@HttpOperation(method = "GET", url = "/reviews/{id}")
@HttpRetry(
   responseCode = [500, 502],
   fixedRetryPolicy = @HttpFixedRetryPolicy(maxRetries = 10, retryDelay = 5)
)
operation getReviews(id : FilmId):FilmReview[]

// Exponential back-off
@HttpOperation(method = "GET", url = "/ratings/{id}")
@HttpRetry(
   responseCode = [500, 502],
   exponentialRetryPolicy = @HttpExponentialRetryPolicy(maxRetries = 10, retryDelay = 5, jitter = 0.5)
)
operation getRatings(id : FilmId):FilmRating[]
```

`retryDelay` is in seconds. `jitter` is a fraction between 0 and 1 (default `0.5`).

## Gotchas

- All variables in HTTP requests **must** have a semantic type. Plain `String`
  or `Int` parameters will not be populated into the URL / query / header.
- `method` is case-sensitive — use uppercase strings (`"GET"`, `"POST"`, etc.).

