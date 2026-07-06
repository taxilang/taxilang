package lang.taxi

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.expressions.LiteralExpression
import lang.taxi.query.TaxiQlQuery
import lang.taxi.types.ObjectType
import lang.taxi.types.PrimitiveType
import lang.taxi.types.SortDirection

/**
 * Tests for collection result-shaping options:
 *    Person[](limit: 10, offset: 20, orderBy: DateOfBirth desc, uniqueBy: PersonId)
 *
 * Covers the syntax across query discovery, named discovery fields, and nested
 * projection fields; option compilation into the AST; and the full set of
 * compiler validation rules.
 */
class CollectionOptionsSpec : DescribeSpec({

   val schema = """
      model Person {
         personId : PersonId inherits String
         name : PersonName inherits String
         dateOfBirth : DateOfBirth inherits Date
         countryCode : CountryCode inherits String
         age : Age inherits Int
         email : EmailAddress inherits String
      }
      model Transaction {
         transactionId : TransactionId inherits String
         transactionDate : TransactionDate inherits Instant
      }
   """.trimIndent()

   fun compileQuery(query: String): TaxiQlQuery =
      schema.compiledWithQuery(query).second

   fun compileWithMessages(query: String): Pair<List<CompilationError>, TaxiQlQuery> {
      val doc = schema.compiled()
      val (messages, queries) = Compiler(source = query, importSources = listOf(doc)).queriesWithErrorMessages()
      return messages to queries.single()
   }

   fun errorsFor(query: String): List<CompilationError> =
      schema.compiledWithQueryProducingCompilationException(query).errors

   describe("collection options - happy path (query discovery)") {
      it("compiles a literal limit") {
         val options = compileQuery("find { Person[](limit: 10) }").typesToFind.single().collectionOptions
         val limit = options.limit.shouldBeInstanceOf<LiteralExpression>()
         limit.value.toString().shouldBe("10")
         options.isNotEmpty.shouldBe(true)
      }

      it("leaves options empty when none are declared") {
         compileQuery("find { Person[] }").typesToFind.single().collectionOptions.isEmpty.shouldBe(true)
      }

      it("leaves options empty when only a predicate is declared") {
         val discovery = compileQuery("find { Person[](CountryCode == 'GB') }").typesToFind.single()
         discovery.collectionOptions.isEmpty.shouldBe(true)
         discovery.constraints.shouldHaveSize(1)
      }

      it("compiles a predicate alongside options, keeping them separate") {
         val discovery = compileQuery("find { Person[](CountryCode == 'GB', limit: 10) }").typesToFind.single()
         discovery.constraints.shouldHaveSize(1)
         discovery.collectionOptions.limit.shouldNotBeNull()
      }

      it("compiles offset and limit together") {
         val options = compileQuery("find { Person[](offset: 20, limit: 10, orderBy: DateOfBirth asc) }")
            .typesToFind.single().collectionOptions
         options.offset.shouldNotBeNull()
         options.limit.shouldNotBeNull()
      }

      it("compiles a single-field orderBy with an explicit direction") {
         val options = compileQuery("find { Person[](orderBy: DateOfBirth desc) }").typesToFind.single().collectionOptions
         options.orderBy.shouldHaveSize(1)
         val term = options.orderBy.single()
         term.direction.shouldBe(SortDirection.DESCENDING)
         term.expression.returnType.toQualifiedName().shortDisplayName.shouldBe("DateOfBirth")
      }

      it("defaults orderBy direction to ascending") {
         val options = compileQuery("find { Person[](orderBy: DateOfBirth) }").typesToFind.single().collectionOptions
         options.orderBy.single().direction.shouldBe(SortDirection.ASCENDING)
      }

      it("compiles a multi-field orderBy list") {
         val options = compileQuery("find { Person[](orderBy: [DateOfBirth desc, PersonName asc]) }")
            .typesToFind.single().collectionOptions
         options.orderBy.shouldHaveSize(2)
         options.orderBy[0].direction.shouldBe(SortDirection.DESCENDING)
         options.orderBy[0].expression.returnType.toQualifiedName().shortDisplayName.shouldBe("DateOfBirth")
         options.orderBy[1].direction.shouldBe(SortDirection.ASCENDING)
         options.orderBy[1].expression.returnType.toQualifiedName().shortDisplayName.shouldBe("PersonName")
      }

      it("compiles a single uniqueBy expression") {
         val options = compileQuery("find { Person[](uniqueBy: PersonId) }").typesToFind.single().collectionOptions
         options.uniqueBy.shouldHaveSize(1)
         options.uniqueBy.single().returnType.toQualifiedName().shortDisplayName.shouldBe("PersonId")
      }

      it("compiles a uniqueBy list") {
         val options = compileQuery("find { Person[](uniqueBy: [CountryCode, EmailAddress]) }")
            .typesToFind.single().collectionOptions
         options.uniqueBy.shouldHaveSize(2)
      }

      it("compiles cursor pagination with after") {
         val query = """
            query FindPeople(cursor: String, pageSize: Int) {
               find { Person[](after: cursor, limit: pageSize, orderBy: PersonName asc) }
            }
         """.trimIndent()
         val options = compileQuery(query).typesToFind.single().collectionOptions
         options.after.shouldNotBeNull()
         options.limit.shouldNotBeNull()
         options.orderBy.shouldHaveSize(1)
      }

      it("compiles a parameterised limit") {
         val query = """
            query FindPeople(maxRows: Int) {
               find { Person[](limit: maxRows) }
            }
         """.trimIndent()
         val limit = compileQuery(query).typesToFind.single().collectionOptions.limit
         limit.shouldNotBeNull()
         limit.returnType.isAssignableTo(PrimitiveType.INTEGER).shouldBe(true)
      }

      it("treats named options as unordered") {
         val a = compileQuery("find { Person[](limit: 10, orderBy: DateOfBirth desc) }")
            .typesToFind.single().collectionOptions
         val b = compileQuery("find { Person[](orderBy: DateOfBirth desc, limit: 10) }")
            .typesToFind.single().collectionOptions
         a.limit.shouldNotBeNull()
         a.orderBy.shouldHaveSize(1)
         b.limit.shouldNotBeNull()
         b.orderBy.shouldHaveSize(1)
      }

      it("compiles the full option set together") {
         val options =
            compileQuery("find { Person[](CountryCode == 'GB', uniqueBy: PersonId, orderBy: DateOfBirth desc, offset: 5, limit: 10) }")
               .typesToFind.single().collectionOptions
         options.limit.shouldNotBeNull()
         options.offset.shouldNotBeNull()
         options.orderBy.shouldHaveSize(1)
         options.uniqueBy.shouldHaveSize(1)
      }
   }

   describe("collection options - field and projection usage") {
      it("compiles options on a named discovery field") {
         val query = compileQuery("find { people : Person[](limit: 10, orderBy: PersonName asc) }")
         val field = query.returnType.shouldBeInstanceOf<ObjectType>().field("people")
         field.collectionOptions.limit.shouldNotBeNull()
         field.collectionOptions.orderBy.shouldHaveSize(1)
      }

      it("compiles options on a nested projection collection field") {
         val query = """
            find { Person[] } as {
               name : PersonName
               transactions : Transaction[](limit: 20, orderBy: TransactionDate desc)
            }[]
         """.trimIndent()
         val resultType = compileQuery(query).returnType.let { lang.taxi.types.Collections.memberTypeOrType(it) }
         val field = resultType.shouldBeInstanceOf<ObjectType>().field("transactions")
         field.collectionOptions.limit.shouldNotBeNull()
         field.collectionOptions.orderBy.shouldHaveSize(1)
         field.collectionOptions.orderBy.single().direction.shouldBe(SortDirection.DESCENDING)
      }

      it("compiles options on the projection result collection") {
         val query = compileQuery(
            """
            find { Person[](limit: 100) } as {
               name : PersonName
            }[](limit: 10)
         """.trimIndent()
         )
         // The source discovery limits to 100...
         query.typesToFind.single().collectionOptions.limit
            .shouldBeInstanceOf<LiteralExpression>().value.toString().shouldBe("100")
         // ...and the projection result collection limits to 10.
         query.projectingExpression.shouldNotBeNull()
            .projection.collectionOptions.limit
            .shouldBeInstanceOf<LiteralExpression>().value.toString().shouldBe("10")
      }
   }

   describe("collection options - top-level projection") {
      it("compiles projection-only options with an orderBy") {
         val query = compileQuery(
            "find { Person[] } as { name : PersonName }[](limit: 10, orderBy: PersonName desc)"
         )
         val projectionOptions = query.projectingExpression.shouldNotBeNull().projection.collectionOptions
         projectionOptions.limit.shouldNotBeNull()
         projectionOptions.orderBy.shouldHaveSize(1)
         val term = projectionOptions.orderBy.single()
         term.direction.shouldBe(SortDirection.DESCENDING)
         term.expression.returnType.toQualifiedName().shortDisplayName.shouldBe("PersonName")
         // The discovery side carries no options.
         query.typesToFind.single().collectionOptions.isEmpty.shouldBe(true)
      }

      it("compiles a multi-term orderBy in projection position") {
         val query = compileQuery(
            "find { Person[] } as { name : PersonName }[](orderBy: [PersonName asc, DateOfBirth desc])"
         )
         val projectionOptions = query.projectingExpression.shouldNotBeNull().projection.collectionOptions
         projectionOptions.orderBy.shouldHaveSize(2)
         projectionOptions.orderBy[0].direction.shouldBe(SortDirection.ASCENDING)
         projectionOptions.orderBy[0].expression.returnType.toQualifiedName().shortDisplayName.shouldBe("PersonName")
         projectionOptions.orderBy[1].direction.shouldBe(SortDirection.DESCENDING)
         projectionOptions.orderBy[1].expression.returnType.toQualifiedName().shortDisplayName.shouldBe("DateOfBirth")
      }

      it("leaves projection options empty when none are declared") {
         val query = compileQuery("find { Person[] } as { name : PersonName }[]")
         query.projectingExpression.shouldNotBeNull().projection.collectionOptions.isEmpty.shouldBe(true)
      }

      it("compiles a parameterised limit in projection position") {
         val query = """
            query FindPeople(maxRows: Int) {
               find { Person[] } as { name: PersonName }[](limit: maxRows)
            }
         """.trimIndent()
         val limit = compileQuery(query).projectingExpression.shouldNotBeNull()
            .projection.collectionOptions.limit
         limit.shouldNotBeNull()
         limit.returnType.isAssignableTo(PrimitiveType.INTEGER).shouldBe(true)
      }

      it("rejects options on a non-collection projection") {
         errorsFor("find { Person[] } as { name : PersonName }(limit: 10)")
            .shouldContainMessageStartingWith("Collection options (limit) can only be applied to collection types")
      }

      it("rejects a duplicated option in projection position") {
         errorsFor("find { Person[] } as { name : PersonName }[](limit: 10, limit: 20)")
            .shouldContainMessage("Collection option 'limit' is specified more than once.")
      }

      it("rejects an unknown option in projection position") {
         errorsFor("find { Person[] } as { name : PersonName }[](take: 10)")
            .shouldContainMessageStartingWith("Unknown collection option 'take'")
      }

      it("rejects a projection option with the wrong value type") {
         errorsFor("find { Person[] } as { name : PersonName }[](limit: 'ten')")
            .shouldContainMessage("Collection option 'limit' expects Int, but found String.")
      }

      it("warns when offset is used without orderBy in projection position") {
         val (messages, _) = compileWithMessages(
            "find { Person[] } as { name : PersonName }[](offset: 20, limit: 10)"
         )
         messages.shouldContainMessage("'offset' used without 'orderBy'; result windows may not be stable.")
      }
   }

   describe("collection options - validation errors") {
      it("rejects options on a non-collection discovery type") {
         errorsFor("find { Person(limit: 10) }")
            .shouldContainMessage("Collection options (limit) can only be applied to collection types, but Person is not a collection.")
      }

      it("rejects options on a non-collection field") {
         errorsFor("find { name : PersonName(limit: 10) }")
            .shouldContainMessage("Collection options (limit) can only be applied to collection types, but PersonName is not a collection.")
      }

      it("rejects an unknown option name") {
         errorsFor("find { Person[](take: 10) }")
            .shouldContainMessage("Unknown collection option 'take'. Valid options are: limit, offset, after, before, orderBy, uniqueBy.")
      }

      it("rejects a duplicated option") {
         errorsFor("find { Person[](limit: 10, limit: 20) }")
            .shouldContainMessage("Collection option 'limit' is specified more than once.")
      }

      it("rejects a limit with the wrong value type") {
         errorsFor("find { Person[](limit: 'ten') }")
            .shouldContainMessage("Collection option 'limit' expects Int, but found String.")
      }

      it("rejects an after cursor with the wrong value type") {
         errorsFor("find { Person[](after: 10) }")
            .shouldContainMessage("Collection option 'after' expects String, but found Int.")
      }

      it("rejects a statically-negative limit") {
         errorsFor("find { Person[](limit: -1) }")
            .shouldContainMessage("Collection option 'limit' must not be negative, but was -1.")
      }

      it("rejects a statically-negative offset") {
         errorsFor("find { Person[](offset: -10) }")
            .shouldContainMessage("Collection option 'offset' must not be negative, but was -10.")
      }

      it("rejects an unknown sort direction") {
         errorsFor("find { Person[](orderBy: DateOfBirth sideways) }")
            .shouldContainMessage("Unknown sort direction 'sideways'. Use 'asc' or 'desc'.")
      }

      it("rejects a sort direction on a scalar option") {
         errorsFor("find { Person[](limit: 10 desc) }")
            .shouldContainMessage("Collection option 'limit' does not support a sort direction.")
      }

      it("rejects a list value for a scalar option") {
         errorsFor("find { Person[](limit: [1, 2]) }")
            .shouldContainMessage("Collection option 'limit' expects a single value, but a list was provided.")
      }

      it("rejects a sort direction on uniqueBy") {
         errorsFor("find { Person[](uniqueBy: PersonId desc) }")
            .shouldContainMessage("Collection option 'uniqueBy' does not support a sort direction.")
      }

      it("rejects combining after and before") {
         val query = """
            query FindPeople(a: String, b: String) {
               find { Person[](after: a, before: b) }
            }
         """.trimIndent()
         errorsFor(query)
            .shouldContainMessage("Collection options 'after' and 'before' are mutually exclusive and may not be combined.")
      }

      it("rejects combining cursor pagination with offset") {
         val query = """
            query FindPeople(cursor: String) {
               find { Person[](after: cursor, offset: 10) }
            }
         """.trimIndent()
         errorsFor(query)
            .shouldContainMessage("Cursor pagination ('after'/'before') may not be combined with 'offset'.")
      }

      it("rejects a predicate declared after options") {
         // Structural: the predicate must appear before named options.
         schema.compiledWithQueryProducingCompilationException("find { Person[](limit: 10, CountryCode == 'GB') }")
      }
   }

   describe("collection options - warnings") {
      it("warns when offset is used without orderBy") {
         val (messages, _) = compileWithMessages("find { Person[](offset: 20, limit: 10) }")
         messages.shouldContainMessage("'offset' used without 'orderBy'; result windows may not be stable.")
      }

      it("does not warn when offset is used with orderBy") {
         val (messages, _) = compileWithMessages("find { Person[](offset: 20, limit: 10, orderBy: DateOfBirth asc) }")
         messages.filter { it.detailMessage.contains("offset") }.shouldBeEmpty()
      }
   }
})
